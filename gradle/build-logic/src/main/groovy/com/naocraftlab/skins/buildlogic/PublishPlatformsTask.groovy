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

abstract class PublishPlatformsTask extends DefaultTask {
    private static final String USER_AGENT =
            'NaoCraftLab/NCL-Skins-Publisher (https://github.com/NaoCraftLab/nclskins)'

    @InputDirectory
    abstract DirectoryProperty getBundleDirectory()

    @Input
    abstract Property<Boolean> getPreflightOnly()
    @Input
    abstract Property<Boolean> getStandaloneReadbackOnly()

    private transient HttpClient client

    PublishPlatformsTask() {
        outputs.upToDateWhen { false }
        preflightOnly.convention(false)
        standaloneReadbackOnly.convention(project.providers.environmentVariable('NCLSKINS_STANDALONE_READBACK_ONLY')
                .map { it == 'true' }.orElse(false))
    }

    @TaskAction
    void publish() {
        File bundle = bundleDirectory.get().asFile
        Map manifest = PublicationSupport.loadManifest(bundle)
        if (manifest.mode == 'local') throw new IllegalStateException('Local preparation is not admitted for publication')
        String modrinthToken = requireSecret('MODRINTH_TOKEN')
        String curseForgeApiKey = requireSecret('CURSEFORGE_API_KEY')
        String curseForgeUploadToken = preflightOnly.get()
                ? '' : requireSecret('CURSEFORGE_UPLOAD_TOKEN')

        publishManifest(manifest, bundle, modrinthToken, curseForgeApiKey, curseForgeUploadToken)
    }

    void publishManifest(
            Map manifest,
            File bundle,
            String modrinthToken,
            String curseForgeApiKey,
            String curseForgeUploadToken) {

        if (manifest.mode == 'local') throw new IllegalStateException('Local preparation is not admitted for publication')
        List<Map> targets = publicationTargets(manifest)
        Map<String, Map<String, List<Map>>> remote = fetchAll(
                manifest, targets, modrinthToken, curseForgeApiKey)
        Map plan = classifyPerTarget(targets, remote)
        requireNoConflicts(plan)
        requirePreserved(manifest, plan)
        boolean beta = betaBackfill(manifest)
        if (beta && standaloneReadbackOnly.get()) requireConfirmedBeta(plan)
        appendSummary('Publication preflight', plan)
        if (preflightOnly.get()) return

        remote = fetchAll(manifest, targets, modrinthToken, curseForgeApiKey)
        Map recheck = classifyPerTarget(targets, remote)
        requireNoConflicts(recheck)
        requirePreserved(manifest, recheck)
        if (beta && standaloneReadbackOnly.get()) requireConfirmedBeta(recheck)
        if (standaloneBackfill(manifest)) {
            Map first = plan.curseforge[StandaloneBackfill.TARGET]
            Map latest = recheck.curseforge[StandaloneBackfill.TARGET]
            if (first.action == 'upload-source' &&
                    (!(latest.action in ['upload-source', 'skip']) || first.remoteId != latest.remoteId)) {
                throw new IllegalStateException('Standalone CurseForge source parent changed after preflight')
            }
        }
        List<String> disappeared = []
        ['modrinth', 'curseforge'].each { String platform ->
            targets.each { Map target ->
                if (plan[platform][target.id].action == 'skip' &&
                        recheck[platform][target.id].action != 'skip') {
                    disappeared.add("${platform} ${target.name}")
                }
            }
        }
        if (!disappeared.isEmpty()) {
            throw new IllegalStateException('Publications disappeared after preflight: ' + disappeared.join(', '))
        }

        Map<String, String> betaIds = [:]
        List<List<String>> results = []
        ['modrinth', 'curseforge'].each { String platform ->
            targets.each { Map target ->
                Map state = recheck[platform][target.id] as Map
                if (state.action == 'skip' || (manifest.preservedTargetIds ?: []).contains(target.id)) {
                    results.add([target.name.toString(), platform, 'skipped', state.remoteId?.toString() ?: ''])
                    return
                }
                Map targetManifest = manifestForTarget(manifest, target)
                File artifact = new File(bundle, "assets/${target.asset.file}")
                File sources = new File(bundle, "assets/${target.sourcesAsset.file}")
                if (state.action in ['update-metadata', 'update-metadata-and-source']) {
                    String remoteId = platform == 'modrinth'
                            ? updateModrinthMetadata(target, state.remoteId.toString(), modrinthToken)
                            : updateCurseForgeMetadata(
                                    targetManifest, target, state.remoteId.toString(), curseForgeUploadToken)
                    if (state.action == 'update-metadata-and-source') {
                        uploadCurseForgeSources(
                                targetManifest, target, sources, remoteId, curseForgeUploadToken)
                    }
                    results.add([target.name.toString(), platform, 'metadata updated', remoteId])
                    return
                }
                String remoteId
                String result
                if (platform == 'modrinth') {
                    remoteId = uploadModrinth(targetManifest, target, artifact, sources, modrinthToken)
                    result = 'uploaded'
                } else {
                    String sourceId
                    if (state.action == 'upload-source') {
                        remoteId = state.remoteId.toString()
                        sourceId = uploadCurseForgeSources(
                                targetManifest, target, sources, remoteId, curseForgeUploadToken)
                        result = 'sources uploaded'
                    } else if (state.action == 'upload') {
                        remoteId = uploadCurseForge(
                                targetManifest, target, artifact, curseForgeUploadToken)
                        sourceId = uploadCurseForgeSources(
                                targetManifest, target, sources, remoteId, curseForgeUploadToken)
                        result = 'uploaded'
                    } else {
                        throw new IllegalStateException(
                                "Unsupported CurseForge publication action ${state.action}")
                    }
                    if (beta) betaIds.sources = sourceId
                }
                if (beta) betaIds[platform] = remoteId
                results.add([target.name.toString(), platform, result, remoteId])
            }
        }
        appendResultSummary(results)
        if (beta && !betaIds.isEmpty()) {
            logger.lifecycle('Standalone marketplace upload IDs: ' + betaIds)
            Map observed = fetchAll(manifest, targets, modrinthToken, curseForgeApiKey)
            Map confirmed = classifyPerTarget(targets, observed)
            requireNoConflicts(confirmed)
            requirePreserved(manifest, confirmed)
            requireConfirmedBeta(confirmed)
            String id = StandaloneBackfill.TARGET
            if (['modrinth', 'curseforge'].any { String platform ->
                confirmed[platform][id].remoteId != (betaIds[platform] ?: recheck[platform][id].remoteId)
            } || (betaIds.sources && !observed.curseforge[id].any { Map child ->
                child.id?.toString() == betaIds.sources && child.parentProjectFileId?.toString() == betaIds.curseforge &&
                        child.fileName == targets.find { it.id == id }.sourcesAsset.file
            })) {
                throw new IllegalStateException('Standalone marketplace readback differs from the accepted IDs')
            }
        }
    }

    static List<Map> publicationTargets(Map manifest) {
        List<Map> targets = new ArrayList<>(manifest.targets as List<Map>)
        if (manifest.serverPlugin instanceof Map && manifest.serverPlugin.publish == true) {
            targets.add(manifest.serverPlugin.publication as Map)
        }
        targets
    }

    private static boolean standaloneBackfill(Map manifest) {
        manifest.componentKind != 'plugin-only' && StandaloneBackfill.supports(manifest.version)
    }

    private static boolean betaBackfill(Map manifest) {
        manifest.componentKind != 'plugin-only' && manifest.version == StandaloneBackfill.BETA_VERSION
    }

    private static void requireConfirmedBeta(Map plan) {
        if (['modrinth', 'curseforge'].any { plan[it][StandaloneBackfill.TARGET]?.action != 'skip' }) {
            throw new IllegalStateException('Standalone marketplace files are not both confirmed; do not repeat uploads on an uncertain outcome')
        }
    }

    static void requirePreserved(Map manifest, Map plan) {
        if (manifest.releasePlanDigest != null && ['modrinth', 'curseforge'].any { String platform ->
            plan[platform].values().any { it.action.toString().startsWith('update-metadata') }
        }) {
            throw new IllegalStateException('Remote metadata changed since release planning')
        }
        if (standaloneBackfill(manifest)) {
            Map target = manifest.targets.find { it.id == StandaloneBackfill.TARGET }
            ['modrinth', 'curseforge'].each { String platform ->
                Map current = plan[platform][target.id] as Map
                Map baseline = target.states[platform] as Map
                boolean missingChild = platform == 'curseforge' && baseline.action == 'upload' &&
                        current.action == 'upload-source' && current.remoteId?.toString() ==~ /[1-9][0-9]*/
                if (current != baseline && !missingChild && !(current.action == 'skip' && baseline.action != 'skip' &&
                        (!baseline.remoteId || current.remoteId == baseline.remoteId))) {
                    throw new IllegalStateException("Standalone ${platform} action changed since planning")
                }
            }
        }
        (manifest.preservedTargetIds ?: []).each { Object id ->
            ['modrinth', 'curseforge'].each { String platform ->
                Map component = ((manifest.targets ?: []) +
                        (manifest.serverPlugin?.publication ? [manifest.serverPlugin.publication] : [])).find { it.id == id } as Map
                Map baseline = component?.states?.get(platform) as Map
                Map current = plan[platform][id] as Map
                boolean unchangedMissingSource = platform == 'curseforge' &&
                        baseline?.action == 'upload-source' && current?.action == 'upload-source' &&
                        baseline.remoteId == current.remoteId
                if ((standaloneBackfill(manifest) && current != baseline) ||
                        (current?.action != 'skip' && !unchangedMissingSource)) {
                    throw new IllegalStateException("Preserved ${platform} ${id} changed since planning")
                }
            }
        }
    }

    Map<String, Map<String, List<Map>>> fetchAll(
            Map manifest, List<Map> targets, String modrinthToken, String curseForgeApiKey) {
        Map<String, Map<String, List<Map>>> result = [modrinth: [:], curseforge: [:]]
        ['modrinth', 'curseforge'].each { String platform ->
            Map<String, List<Map>> byProject = [:]
            targets.each { Map target ->
                Map view = manifestForTarget(manifest, target)
                String projectId = view.platforms[platform].projectId.toString()
                if (platform == 'curseforge') {
                    view = new LinkedHashMap(view) + [curseForgeSourceParents: targets.findAll {
                        manifestForTarget(manifest, it).platforms.curseforge.projectId.toString() == projectId
                    }.collect { it.asset.file.toString() }]
                }
                if (!byProject.containsKey(projectId)) {
                    byProject[projectId] = platform == 'modrinth'
                            ? fetchModrinth(view, modrinthToken)
                            : fetchCurseForge(view, curseForgeApiKey)
                }
                result[platform][target.id.toString()] = byProject[projectId]
            }
        }
        result
    }

    Map classifyPerTarget(List<Map> targets, Map<String, Map<String, List<Map>>> remote) {
        Map result = [modrinth: [:], curseforge: [:]]
        result.each { String platform, Map states ->
            targets.each { Map target ->
                states[target.id] = PublicationSupport.classify(
                        platform, target, remote[platform][target.id.toString()])
            }
        }
        result
    }

    static Map manifestForTarget(Map manifest, Map target) {
        if (!(target.platforms instanceof Map) && !(target.releaseNotes instanceof String)) return manifest
        Map notes = new LinkedHashMap(manifest.releaseNotes as Map)
        if (target.releaseNotes instanceof String) notes.text = target.releaseNotes
        new LinkedHashMap(manifest) + [platforms: target.platforms ?: manifest.platforms, releaseNotes: notes]
    }

    Map classifyAll(List<Map> targets, Map<String, List<Map>> remote) {
        Map result = [modrinth: [:], curseforge: [:]]
        result.each { String platform, Map states ->
            targets.each { Map target ->
                states[target.id] = PublicationSupport.classify(platform, target, remote[platform])
            }
        }
        result
    }

    void requireNoConflicts(Map plan) {
        List<String> conflicts = []
        plan.each { String platform, Map states ->
            states.each { Object target, Object raw ->
                Map state = raw as Map
                if (state.action == 'conflict') conflicts.add("${platform} ${target}: ${state.reason}")
            }
        }
        if (!conflicts.isEmpty()) {
            throw new IllegalStateException('Publication preflight found conflicts:\n- ' + conflicts.join('\n- '))
        }
    }

    List<Map> fetchModrinth(Map manifest, String token) {
        String projectId = manifest.platforms.modrinth.projectId.toString()
        Object payload = json(request(
                'GET', "${apiBase('MODRINTH_API_BASE', 'https://api.modrinth.com/v2')}/project/${projectId}/version",
                ['Authorization': token], null, null, [200] as Set<Integer>, [token]))
        if (!(payload instanceof List)) throw new IllegalStateException('Modrinth version list is not an array')
        (payload as List).findAll { it instanceof Map } as List<Map>
    }

    List<Map> fetchCurseForge(Map manifest, String apiKey) {
        String projectId = manifest.platforms.curseforge.projectId.toString()
        String base = apiBase('CURSEFORGE_API_BASE', 'https://api.curseforge.com')
        List<Map> files = []
        int index = 0
        int pageSize = 50
        boolean strict = betaBackfill(manifest)
        Integer expectedTotal = null
        Set<String> seenIds = [] as Set
        while (true) {
            Object payload = json(request(
                    'GET', "${base}/v1/mods/${projectId}/files?index=${index}&pageSize=${pageSize}",
                    ['X-API-Key': apiKey], null, null, [200] as Set<Integer>, [apiKey]))
            if (!(payload instanceof Map) || !(payload.data instanceof List)) {
                throw new IllegalStateException('CurseForge file list has no data array')
            }
            List<Map> page = (payload.data as List).findAll { it instanceof Map } as List<Map>
            files.addAll(page)
            Map pagination = payload.pagination instanceof Map ? payload.pagination as Map : [:]
            int resultCount = pagination.resultCount instanceof Number
                    ? (pagination.resultCount as Number).intValue() : page.size()
            Integer totalCount = pagination.totalCount instanceof Number
                    ? (pagination.totalCount as Number).intValue() : null
            if (strict) {
                if (pagination.index != index || totalCount == null || pagination.totalCount != totalCount || totalCount < 0 ||
                        totalCount > 10_000 || (expectedTotal != null && expectedTotal != totalCount) ||
                        pagination.resultCount != page.size() || page.size() != payload.data.size() ||
                        page.size() > pageSize || index + resultCount > totalCount ||
                        (resultCount == 0 && index < totalCount) || page.any { Map row ->
                            !(row.id?.toString() ==~ /[1-9][0-9]*/) || !seenIds.add(row.id.toString())
                        }) {
                    throw new IllegalStateException('Incomplete or inconsistent CurseForge publication inventory')
                }
                expectedTotal = totalCount
            }
            index += resultCount
            if (resultCount == 0 || (totalCount != null && index >= totalCount) ||
                    (totalCount == null && page.size() < pageSize)) break
            if (index > 10_000) throw new IllegalStateException('CurseForge pagination exceeded 10000 files')
        }
        Map aliases = [:]
        Map historicalParents = [:]
        if (standaloneBackfill(manifest)) {
            historicalParents = StandaloneBackfill.historicalAssets(manifest.version.toString()).values().collectEntries { [(it.curseforge): it] }
            (manifest.curseForgeSourceParents ?: []).each { String primary ->
                [primary, primary.replace('.jar', '-sources.jar')].each { String name ->
                    aliases[name.replace('+', '-')] = name
                }
            }
        }
        Closure canonical = { name -> aliases[name] ?: name }
        List<Map> parents = files.findAll { canonical(it.fileName) in (manifest.curseForgeSourceParents ?: []) }
        parents.each { Map parent ->
            String website = apiBase('CURSEFORGE_WEBSITE_API_BASE', 'https://www.curseforge.com')
            Object additional = json(request('GET', "${website}/api/v1/mods/${projectId}/files/${parent.id}/additional-files",
                    [:], null, null, [200] as Set<Integer>, []))
            if (!(additional instanceof Map) || !(additional.data instanceof List) || additional.data.size() > 1000) {
                throw new IllegalStateException('Invalid CurseForge additional-file inventory')
            }
            Map historical = historicalParents[parent.id.toString()] as Map
            if (historical && canonical(parent.fileName) != historical.file) throw new IllegalStateException('Historical CurseForge parent changed')
            Set<String> children = [] as Set
            additional.data.each { Object entry ->
                if (!(entry instanceof Map) || !(entry.id instanceof Number) ||
                        entry.projectId?.toString() != projectId ||
                        entry.parentProjectFileId?.toString() != parent.id.toString() ||
                        !children.add(entry.id.toString())) {
                    throw new IllegalStateException('Invalid or duplicate CurseForge child identity')
                }
                if (historical && (entry.id != historical.curseforgeSource || canonical(entry.fileName) != historical.file.replace('.jar','-sources.jar'))) {
                    throw new IllegalStateException('Historical CurseForge child identity changed')
                }
                boolean tolerateHistorical404 = historical && manifest.version == StandaloneBackfill.VERSION
                HttpResult response = request('GET', "${base}/v1/mods/${projectId}/files/${entry.id}",
                        ['X-API-Key': apiKey], null, null, (tolerateHistorical404 ? [200,404] : [200]) as Set<Integer>, [apiKey])
                if (tolerateHistorical404 && response.status == 404) return
                Object detail = json(response)
                Map child = detail instanceof Map && detail.data instanceof Map ? detail.data as Map : [:]
                if (child.id != entry.id || child.modId?.toString() != projectId ||
                        child.parentProjectFileId?.toString() != parent.id.toString() ||
                        canonical(child.fileName) != canonical(entry.fileName) || !(child.hashes instanceof List) || child.hashes.isEmpty()) {
                    throw new IllegalStateException('CurseForge child detail differs from parent inventory')
                }
                List<Map> existing = files.findAll { it.id == child.id }
                if (existing.size() > 1 || (!existing.isEmpty() && existing.first() != child)) {
                    throw new IllegalStateException('Conflicting CurseForge child records')
                }
                if (existing.isEmpty()) files.add(child)
            }
        }
        if (files.any { Map f ->
            Map parent = historicalParents[f.parentProjectFileId?.toString()]
            parent && (f.id != parent.curseforgeSource || canonical(f.fileName) != parent.file.replace('.jar','-sources.jar'))
        }) throw new IllegalStateException('Historical CurseForge file identity changed')
        aliases.isEmpty() ? files : files.collect { Map f -> new LinkedHashMap(f) + [fileName: canonical(f.fileName)] }
    }

    String uploadModrinth(Map manifest, Map target, File artifact, File sources, String token) {
        Map metadata = PublicationSupport.modrinthMetadata(manifest, target)
        String boundary = "NclSkins${UUID.randomUUID().toString().replace('-', '')}"
        byte[] body = PublicationSupport.multipart([
                [name: 'data', filename: null, contentType: 'application/json',
                 bytes: JsonOutput.toJson(metadata).getBytes(StandardCharsets.UTF_8)],
                [name: 'file', filename: artifact.name, contentType: 'application/java-archive',
                 bytes: artifact.bytes],
                [name: 'sources', filename: sources.name, contentType: 'application/java-archive',
                 bytes: sources.bytes]
        ], boundary)
        Object payload = json(request(
                'POST', "${apiBase('MODRINTH_API_BASE', 'https://api.modrinth.com/v2')}/version",
                ['Authorization': token], body, "multipart/form-data; boundary=${boundary}",
                [200, 201] as Set<Integer>, [token]))
        if (!(payload instanceof Map) || payload.id == null) {
            throw new IllegalStateException("Modrinth upload for ${target.name} returned no version ID")
        }
        payload.id.toString()
    }

    String updateModrinthMetadata(Map target, String remoteId, String token) {
        Map metadata = [
                game_versions: target.gameVersions,
                loaders      : PublicationSupport.desiredLoaders(target) as List
        ]
        request(
                'PATCH', "${apiBase('MODRINTH_API_BASE', 'https://api.modrinth.com/v2')}" +
                        "/version/${URLEncoder.encode(remoteId, StandardCharsets.UTF_8)}",
                ['Authorization': token],
                JsonOutput.toJson(metadata).getBytes(StandardCharsets.UTF_8),
                'application/json', [204] as Set<Integer>, [token])
        remoteId
    }

    String uploadCurseForge(Map manifest, Map target, File artifact, String token) {
        uploadCurseForgeFile(
                manifest, target, artifact, PublicationSupport.curseForgeMetadata(manifest, target), token)
    }

    String uploadCurseForgeSources(
            Map manifest, Map target, File sources, String parentFileId, String token) {
        uploadCurseForgeFile(
                manifest, target, sources,
                PublicationSupport.curseForgeSourcesMetadata(manifest, target, parentFileId), token)
    }

    String updateCurseForgeMetadata(
            Map manifest, Map target, String remoteId, String token) {
        long fileId
        try {
            fileId = Long.parseLong(remoteId)
        } catch (NumberFormatException error) {
            throw new IllegalStateException("invalid CurseForge file ID: ${remoteId}", error)
        }
        Map metadata = [
                fileID          : fileId,
                gameVersionNames: PublicationSupport.curseForgeMetadata(
                        manifest, target).gameVersionNames
        ]
        String boundary = "NclSkins${UUID.randomUUID().toString().replace('-', '')}"
        byte[] body = PublicationSupport.multipart([
                [name: 'metadata', filename: null, contentType: 'application/json',
                 bytes: JsonOutput.toJson(metadata).getBytes(StandardCharsets.UTF_8)]
        ], boundary)
        Object payload = json(request(
                'POST', "${apiBase('CURSEFORGE_UPLOAD_API_BASE', 'https://minecraft.curseforge.com')}" +
                        "/api/projects/${manifest.platforms.curseforge.projectId}/update-file",
                ['X-Api-Token': token], body, "multipart/form-data; boundary=${boundary}",
                [200, 201] as Set<Integer>, [token]))
        Object returned = payload instanceof Map ? payload.id : null
        if (returned == null || returned.toString() != remoteId) {
            throw new IllegalStateException(
                    "CurseForge metadata update returned another file ID: ${returned}")
        }
        remoteId
    }

    String uploadCurseForgeFile(Map manifest, Map target, File artifact, Map metadata, String token) {
        String boundary = "NclSkins${UUID.randomUUID().toString().replace('-', '')}"
        byte[] body = PublicationSupport.multipart([
                [name: 'metadata', filename: null, contentType: 'application/json',
                 bytes: JsonOutput.toJson(metadata).getBytes(StandardCharsets.UTF_8)],
                [name: 'file', filename: artifact.name, contentType: 'application/java-archive',
                 bytes: artifact.bytes]
        ], boundary)
        Object payload = json(request(
                'POST', "${apiBase('CURSEFORGE_UPLOAD_API_BASE', 'https://minecraft.curseforge.com')}" +
                        "/api/projects/${manifest.platforms.curseforge.projectId}/upload-file",
                ['X-Api-Token': token], body, "multipart/form-data; boundary=${boundary}",
                [200, 201] as Set<Integer>, [token]))
        Object id = payload instanceof Map ? payload.id : null
        if (id == null && payload instanceof Map && payload.data instanceof Map) id = payload.data.id
        if (id == null) throw new IllegalStateException("CurseForge upload for ${target.name} returned no file ID")
        id.toString()
    }

    HttpResult request(
            String method,
            String url,
            Map<String, String> headers,
            byte[] body,
            String contentType,
            Set<Integer> expectedStatuses,
            List<String> secrets) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(90))
                .header('User-Agent', USER_AGENT)
                .header('Accept', 'application/json')
        headers.each { String name, String value -> builder.header(name, value) }
        if (contentType != null) builder.header('Content-Type', contentType)
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body)
        HttpResponse<byte[]> response
        try {
            response = ReleaseHttp.send(httpClient(),
                    builder.method(method, publisher).build(), HttpResponse.BodyHandlers.ofByteArray())
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt()
            throw new IllegalStateException("${method} ${url} was interrupted", error)
        } catch (IOException error) {
            throw new IllegalStateException("${method} ${url} failed: ${error.message}", error)
        }
        String responseBody = new String(response.body(), StandardCharsets.UTF_8)
        if (!expectedStatuses.contains(response.statusCode())) {
            secrets.findAll { it != null && it.size() >= 8 }.each {
                responseBody = responseBody.replace(it, '[redacted]')
            }
            throw new IllegalStateException("${method} ${url} returned HTTP ${response.statusCode()}" +
                    (responseBody.trim() ? ": ${responseBody.take(4096)}" : ''))
        }
        new HttpResult(response.statusCode(), responseBody)
    }

    Object json(HttpResult response) {
        if (response.body.isBlank()) return [:]
        try {
            new JsonSlurper().parseText(response.body)
        } catch (Exception error) {
            throw new IllegalStateException('Publication API returned invalid JSON', error)
        }
    }

    String requireSecret(String name) {
        String value = System.getenv(name)?.trim()
        if (value == null || value.isBlank()) throw new IllegalStateException("required secret ${name} is not set")
        value
    }

    String apiBase(String environmentName, String fallback) {
        (System.getenv(environmentName) ?: fallback).replaceAll('/+$', '')
    }

    private HttpClient httpClient() {
        if (client == null) {
            client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(30))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build()
        }
        client
    }

    void appendSummary(String title, Map plan) {
        File summary = summaryFile()
        if (summary == null) return
        summary << "## ${title}\n\n| Target | Platform | Action |\n|---|---|---|\n"
        plan.each { String platform, Map states ->
            states.each { Object target, Object state ->
                summary << "| ${target} | ${platform} | ${(state as Map).action} |\n"
            }
        }
        summary << '\n'
    }

    void appendResultSummary(List<List<String>> rows) {
        File summary = summaryFile()
        if (summary == null) return
        summary << "## Platform publication\n\n| Version | Platform | Result | Remote ID |\n|---|---|---|---|\n"
        rows.each { List<String> row -> summary << "| ${row.join(' | ')} |\n" }
        summary << '\n'
    }

    File summaryFile() {
        String path = System.getenv('GITHUB_STEP_SUMMARY')
        path == null || path.isBlank() ? null : new File(path)
    }

    static final class HttpResult {
        final int status
        final String body

        HttpResult(int status, String body) {
            this.status = status
            this.body = body
        }
    }
}
