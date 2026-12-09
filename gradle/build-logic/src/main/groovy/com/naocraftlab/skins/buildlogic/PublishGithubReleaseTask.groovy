package com.naocraftlab.skins.buildlogic

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.TaskAction

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

abstract class PublishGithubReleaseTask extends DefaultTask {
    private static final String API_VERSION = '2022-11-28'
    private static final String USER_AGENT =
            'NaoCraftLab/NCL-Skins-Publisher (https://github.com/NaoCraftLab/nclskins)'

    @InputDirectory
    abstract DirectoryProperty getBundleDirectory()

    @Input
    abstract Property<Boolean> getPreflightOnly()

    private transient HttpClient client

    PublishGithubReleaseTask() {
        outputs.upToDateWhen { false }
        preflightOnly.convention(false)
    }

    @TaskAction
    void publish() {
        File bundle = bundleDirectory.get().asFile
        Map manifest = PublicationSupport.loadManifest(bundle)
        if (manifest.mode == 'local') throw new IllegalStateException('Local preparation is not admitted for publication')
        String token = requireEnvironment('GITHUB_TOKEN')
        String repository = requireRepository()
        String api = apiBase()
        Map tag = readTag(api, repository, manifest.version.toString(), token)
        String remoteTagCommit = tag.commit
        if (remoteTagCommit != manifest.tagCommit) {
            throw new IllegalStateException(
                    "Remote tag commit ${remoteTagCommit} differs from verified release tag " +
                            manifest.tagCommit)
        }
        boolean standalone = manifest.componentKind != 'plugin-only' && StandaloneBackfill.supports(manifest.version)
        if (manifest.componentKind == 'plugin-only' || standalone) {
            ReleasePlan.requireSourceBranch(manifest.sourceBranch?.toString(), manifest.version.toString())
            Map sourceReference = json(request('GET',
                    "${api}/repos/${repository}/git/ref/heads/${encodePath(manifest.sourceBranch.toString())}",
                    headers(token), null, null, [200] as Set<Integer>, token)) as Map
            String tip = sourceReference.object?.sha?.toString()
            if (sourceReference.ref != "refs/heads/${manifest.sourceBranch}".toString() ||
                    sourceReference.object?.type != 'commit' || !(tip ==~ /[0-9a-f]{40}/)) {
                throw new IllegalStateException('Remote source branch reference is malformed')
            }
            if (tip != manifest.sourceCommit) {
                if (standalone) throw new IllegalStateException('Standalone source branch changed since planning')
                Map comparison = json(request('GET',
                        "${api}/repos/${repository}/compare/${manifest.sourceCommit}...${tip}",
                        headers(token), null, null, [200] as Set<Integer>, token)) as Map
                if (comparison.status != 'ahead' || comparison.base_commit?.sha != manifest.sourceCommit ||
                        comparison.merge_base_commit?.sha != manifest.sourceCommit) {
                    throw new IllegalStateException('Remote source branch does not contain pinned plugin source')
                }
            }
        }
        Map release = findRelease(api, repository, manifest.version.toString(), token)
        if (standalone) {
            requireStandaloneIdentity(manifest, release, tag, repository)
        }
        if (manifest.mode in ['moved-tag', 'backfill', 'reconcile-tag'] && release == null) {
            throw new IllegalStateException(
                    'moved-tag/backfill/reconcile-tag requires an existing GitHub Release')
        }

        Map plan = GithubReleaseSupport.plan(
                manifest,
                release == null ? [] : release.assets as List<Map>,
                { Map asset -> remoteSha256(api, repository, asset, token) })
        requireNoConflicts(plan)
        if (manifest.existingRelease != null) {
            if (release?.id != manifest.existingRelease.id ||
                    !(release.body in [manifest.existingRelease.body, releaseBody(manifest)])) {
                throw new IllegalStateException('Existing GitHub release changed since planning')
            }
            (manifest.preservedGithub as List<Map>).each { Map preserved ->
                if (!(plan.actions as List<Map>).any { it.file == preserved.file && it.action == 'keep' }) {
                    throw new IllegalStateException("Preserved GitHub asset disappeared: ${preserved.file}")
                }
            }
        }
        if (preflightOnly.get()) {
            appendSummary(manifest, plan)
            return
        }

        Map metadata = [
                tag_name   : manifest.version,
                name       : "NCL Skins ${manifest.version}".toString(),
                body       : releaseBody(manifest),
                draft      : false,
                prerelease : manifest.prerelease,
                make_latest: manifest.prerelease ? 'false' : 'true'
        ]
        if (release == null) {
            release = json(request(
                    'POST', "${api}/repos/${repository}/releases", headers(token),
                    JsonOutput.toJson(metadata).getBytes(StandardCharsets.UTF_8),
                    'application/json', [201] as Set<Integer>, token)) as Map
        } else if (manifest.componentKind != 'plugin-only' &&
                (manifest.existingRelease == null || release.body != metadata.body)) {
            Map update = manifest.existingRelease == null ? new LinkedHashMap(metadata) : [body: metadata.body]
            update.remove('tag_name')
            release = json(request(
                    'PATCH', "${api}/repos/${repository}/releases/${release.id}", headers(token),
                    JsonOutput.toJson(update).getBytes(StandardCharsets.UTF_8),
                    'application/json', [200] as Set<Integer>, token)) as Map
        }
        String releaseId = required(release.id, 'GitHub Release ID')

        (plan.actions as List<Map>).findAll { it.action == 'upload' }.each { Map action ->
            File asset = new File(bundle, "assets/${action.file}")
            String encodedName = URLEncoder.encode(action.file.toString(), StandardCharsets.UTF_8)
            Map uploaded = json(request(
                    'POST', "${uploadBase()}/repos/${repository}/releases/${releaseId}/assets?name=${encodedName}",
                    headers(token), asset.bytes, 'application/java-archive',
                    [201] as Set<Integer>, token)) as Map
            required(uploaded.id, "uploaded GitHub asset ID for ${action.file}")
        }

        if (manifest.pluginReplacement != null) {
            Map afterUpload = findRelease(api, repository, manifest.version.toString(), token)
            requireHistoricalRelease(manifest, afterUpload)
            Map cleanup = GithubReleaseSupport.plan(manifest, afterUpload.assets as List<Map>,
                    { Map asset -> remoteSha256(api, repository, asset, token) })
            requireNoConflicts(cleanup)
            String pluginFile = manifest.serverPlugin.artifact.file.toString()
            if (!(cleanup.actions as List<Map>).any { it.file == pluginFile && it.action == 'keep' }) {
                throw new IllegalStateException('New plugin upload must be verified before deleting the previous build')
            }
            (cleanup.actions as List<Map>).findAll { it.action == 'delete-previous-plugin' }.each { Map action ->
                request('DELETE', "${api}/repos/${repository}/releases/assets/${action.remoteId}",
                        headers(token), null, null, [204] as Set<Integer>, token)
            }
        }

        Map finalRelease = findRelease(api, repository, manifest.version.toString(), token)
        if (finalRelease == null) throw new IllegalStateException('GitHub Release disappeared after publication')
        if (standalone) requireStandaloneIdentity(manifest, finalRelease,
                readTag(api, repository, manifest.version.toString(), token), repository)
        requireHistoricalRelease(manifest, finalRelease)
        Map finalPlan = GithubReleaseSupport.plan(
                manifest, finalRelease.assets as List<Map>,
                { Map asset -> remoteSha256(api, repository, asset, token) })
        List<Map> incomplete = (finalPlan.actions as List<Map>).findAll { it.action != 'keep' }
        if (!incomplete.isEmpty()) {
            throw new IllegalStateException('GitHub Release verification failed: ' +
                    incomplete.collect { "${it.action} ${it.file}" }.join(', '))
        }
        appendSummary(manifest, finalPlan)
    }

    static void requireHistoricalRelease(Map manifest, Map release) {
        if (manifest.componentKind == 'plugin-only' &&
                (release?.id != manifest.existingRelease.id || release?.body != manifest.existingRelease.body)) {
            throw new IllegalStateException('Historical GitHub Release changed since planning')
        }
    }

    private Map readTag(String api, String repository, String version, String token) {
        Map reference = json(request('GET', "${api}/repos/${repository}/git/ref/tags/${encodePath(version)}",
                headers(token), null, null, [200] as Set<Integer>, token)) as Map
        String commit = resolveTagCommit(reference) { String object ->
            json(request('GET', "${api}/repos/${repository}/git/tags/${object}",
                    headers(token), null, null, [200] as Set<Integer>, token)) as Map
        }
        [object: reference.object.sha, commit: commit]
    }

    private static void requireStandaloneIdentity(Map manifest, Map release, Map tag, String repository) {
        StandaloneBackfill.requireIdentity(release, tag.object as String, tag.commit as String, manifest.version.toString())
        if (repository != 'NaoCraftLab/nclskins' || release.draft != false || tag.object != manifest.tagObject) {
            throw new IllegalStateException('Standalone historical release or tag changed')
        }
    }

    static String releaseBody(Map manifest) {
        if (manifest.existingRelease != null) {
            if (manifest.componentKind == 'plugin-only') return manifest.existingRelease.body as String
            String existing = (manifest.existingRelease.body ?: '').toString()
            boolean existingPlugin = manifest.pluginReplacement != null ||
                    (manifest.preservedGithub ?: []).any { it.file.toString().startsWith('nclskins-plugin-') }
            if (existingPlugin || manifest.serverPlugin?.publish != true) return existing
            String notes = (manifest.serverPlugin.publication.releaseNotes ?: '').toString().trim()
            if (notes.isBlank()) {
                throw new IllegalStateException('Published server plugin requires non-empty release notes')
            }
            return existing + (existing.isEmpty() ? '' : '\n\n') + "## Plugin Changelog\n\n${notes}\n"
        }
        List<String> sections = []
        if (manifest.targets instanceof List && !(manifest.targets as List).isEmpty()) {
            String notes = manifest.releaseNotes.text.toString().trim()
            if (notes.isBlank()) {
                throw new IllegalStateException('Published mod targets require non-empty release notes')
            }
            sections.add("## Mod Changelog\n\n${notes}".toString())
        }
        Map server = manifest.serverPlugin as Map
        if (server.publish == true) {
            String notes = (server.publication.releaseNotes ?: '').toString().trim()
            if (notes.isBlank()) {
                throw new IllegalStateException('Published server plugin requires non-empty release notes')
            }
            sections.add("## Plugin Changelog\n\n${notes}".toString())
        }
        if (sections.isEmpty()) {
            throw new IllegalStateException('GitHub Release must contain a mod or plugin component')
        }
        sections.join('\n\n') + '\n'
    }

    static String resolveTagCommit(Map reference, Closure<Map> fetchAnnotatedTag) {
        Object raw = reference.object
        Set<String> seen = [] as Set<String>
        for (int depth = 0; depth < 5; depth++) {
            if (!(raw instanceof Map)) {
                throw new IllegalStateException('GitHub tag reference object is malformed')
            }
            Map object = raw as Map
            String type = object.type?.toString()
            String sha = object.sha?.toString()
            if (!(sha ==~ /[0-9a-f]{40}/) || !(type in ['commit', 'tag'])) {
                throw new IllegalStateException('GitHub tag reference object is malformed')
            }
            if (type == 'commit') return sha
            if (!seen.add(sha)) {
                throw new IllegalStateException('GitHub annotated tag chain contains a cycle')
            }
            Map annotated = fetchAnnotatedTag.call(sha)
            raw = annotated?.object
        }
        throw new IllegalStateException('GitHub annotated tag chain is too deep')
    }

    Map findRelease(String api, String repository, String tag, String token) {
        HttpResult response = request(
                'GET', "${api}/repos/${repository}/releases/tags/${encodePath(tag)}",
                headers(token), null, null, [200, 404] as Set<Integer>, token)
        if (response.status == 404) return null
        Object parsed = json(response)
        if (!(parsed instanceof Map) || !(parsed.assets instanceof List) || parsed.id == null) {
            throw new IllegalStateException('GitHub Release response is malformed')
        }
        parsed as Map
    }

    String remoteSha256(String api, String repository, Map asset, String token) {
        String digest = asset.digest?.toString()
        if (digest?.startsWith('sha256:') && digest.substring('sha256:'.length()) ==~ /[0-9a-f]{64}/) {
            return digest.substring('sha256:'.length())
        }
        String downloadUrl = required(asset.browser_download_url, 'GitHub release asset download URL')
        URI uri = URI.create(downloadUrl)
        if (uri.scheme != 'https' || uri.host != 'github.com' ||
                !uri.path.startsWith("/${repository}/releases/download/")) {
            throw new IllegalStateException('GitHub release asset download URL is not allowed')
        }
        HttpResult response = request(
                'GET', downloadUrl, [:], null, null,
                [200] as Set<Integer>, null, false)
        CatalogTools.sha256(response.body)
    }

    HttpResult request(
            String method,
            String url,
            Map<String, String> requestHeaders,
            byte[] body,
            String contentType,
            Set<Integer> expectedStatuses,
            String secret,
            boolean acceptJson = true) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(90))
                .header('User-Agent', USER_AGENT)
        if (acceptJson) builder.header('Accept', 'application/vnd.github+json')
        requestHeaders.each { String name, String value -> builder.setHeader(name, value) }
        if (contentType != null) builder.header('Content-Type', contentType)
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body)
        int status
        byte[] responseBytes
        try {
            HttpRequest built = builder.method(method, publisher).build()
            if (method == 'GET' && URI.create(url).path.contains('/compare/')) {
                def response = ReleaseHttp.send(httpClient(), built, HttpResponse.BodyHandlers.ofInputStream())
                status = response.statusCode()
                response.body().withCloseable { input -> responseBytes = input.readNBytes(2097153) }
                if (responseBytes.length > 2097152) throw new IllegalStateException('GitHub comparison exceeds byte limit')
            } else {
                def response = ReleaseHttp.send(httpClient(), built, HttpResponse.BodyHandlers.ofByteArray())
                status = response.statusCode()
                responseBytes = response.body()
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt()
            throw new IllegalStateException("${method} ${url} was interrupted", error)
        } catch (IOException error) {
            throw new IllegalStateException("${method} ${url} failed: ${error.message}", error)
        }
        if (!expectedStatuses.contains(status)) {
            String responseBody = new String(responseBytes, StandardCharsets.UTF_8)
            if (secret != null && secret.size() >= 8) responseBody = responseBody.replace(secret, '[redacted]')
            throw new IllegalStateException("${method} ${url} returned HTTP ${status}" +
                    (responseBody.trim() ? ": ${responseBody.take(4096)}" : ''))
        }
        new HttpResult(status, responseBytes)
    }

    Object json(HttpResult response) {
        if (response.body.length == 0) return [:]
        try {
            new JsonSlurper().parse(response.body)
        } catch (Exception error) {
            throw new IllegalStateException('GitHub API returned invalid JSON', error)
        }
    }

    Map<String, String> headers(String token) {
        ['Authorization': "Bearer ${token}".toString(), 'X-GitHub-Api-Version': API_VERSION]
    }

    String requireEnvironment(String name) {
        String value = System.getenv(name)?.trim()
        if (value == null || value.isBlank()) throw new IllegalStateException("required environment ${name} is not set")
        value
    }

    String requireRepository() {
        String repository = requireEnvironment('GITHUB_REPOSITORY')
        if (!(repository ==~ /[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+/)) {
            throw new IllegalStateException('GITHUB_REPOSITORY is invalid')
        }
        repository
    }

    String apiBase() {
        (System.getenv('GITHUB_API_URL') ?: 'https://api.github.com').replaceAll('/+$', '')
    }

    String uploadBase() {
        (System.getenv('GITHUB_UPLOAD_URL') ?: 'https://uploads.github.com').replaceAll('/+$', '')
    }

    private HttpClient httpClient() {
        if (client == null) {
            client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(30))
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build()
        }
        client
    }

    void requireNoConflicts(Map plan) {
        List<Map> conflicts = plan.conflicts as List<Map>
        if (!conflicts.isEmpty()) {
            throw new IllegalStateException('GitHub Release conflicts: ' +
                    conflicts.collect { "${it.file}: ${it.reason}" }.join('; '))
        }
    }

    void appendSummary(Map manifest, Map plan) {
        String path = System.getenv('GITHUB_STEP_SUMMARY')
        if (path == null || path.isBlank()) return
        File summary = new File(path)
        summary << "## GitHub Release ${manifest.version} production JARs\n\n" +
                "Individual source JARs remain in the verified bundle for marketplaces only.\n\n" +
                "| Asset | Result |\n|---|---|\n"
        (plan.actions as List<Map>).each { Map action -> summary << "| ${action.file} | ${action.action} |\n" }
        summary << '\n'
    }

    static String required(Object value, String label) {
        if (value == null || value.toString().isBlank()) throw new IllegalStateException("${label} is missing")
        value.toString()
    }

    static String encodePath(String value) {
        URLEncoder.encode(value, StandardCharsets.UTF_8).replace('+', '%20')
    }

    static final class HttpResult {
        final int status
        final byte[] body

        HttpResult(int status, byte[] body) {
            this.status = status
            this.body = body
        }
    }
}
