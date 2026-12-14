package com.naocraftlab.skins.buildlogic


import groovy.json.JsonSlurper

import java.nio.charset.StandardCharsets
import java.nio.file.Files

final class PublicationSupport {
    static void requirePublicationScope(String version, String channel, Map platforms,
                                        List<Map> targets, Map plugin, boolean pluginOnly) {
        Map catalog = PublicationSupport.getResourceAsStream('/release/targets.json').withCloseable { stream ->
            CatalogTools.materialize(new JsonSlurper().parse(stream)) as Map
        }
        List<Map> expected = pluginOnly ? [] : CatalogTools.releaseTargets(catalog, version)
        if (targets*.id != expected*.id || platforms != catalog.mod.platforms ||
                (pluginOnly && !plugin) || (plugin && (plugin.gameVersions != AssembleReleaseTask.serverPluginGameVersions(catalog) ||
                plugin.minecraftVersion != plugin.gameVersions.first() || plugin.platforms != catalog.serverPlugin.platforms))) {
            throw new IllegalStateException('Incorrect release selection or platform scope')
        }
        if (!pluginOnly && version in ['1.3.3', '1.4.0-beta.5']) {
            Map neo = targets.find { it.id == StandaloneBackfill.TARGET }
            if (targets.size() != 14 || targets.find { it.id == 'fabric-26.4' }?.gameVersions != ['26.4'] ||
                    neo?.gameVersions != ['26.4'] || neo.releaseNotes != null || neo.platforms != null ||
                    neo.dependencies?.modrinth?.toSorted { it.projectId } != [
                            [projectId: 'bTTf2DEw', type: 'optional'], [projectId: 'h1E7sQNL', type: 'optional']] ||
                    neo.dependencies?.curseforge?.toSorted { it.projectId } != [
                            [projectId: 439870, slug: 'custom-player-models', type: 'optional'],
                            [projectId: 560832, slug: 'sqlite-jdbc', type: 'optional']]) {
                throw new IllegalStateException('Incorrect historical CPM publication scope')
            }
        }
        expected.eachWithIndex { Map target, int index ->
            Map actual = targets[index]
            Map listing = AssembleReleaseTask.publicationTarget(catalog, target,
                    [version: version, channel: channel], actual.asset as Map, actual.sourcesAsset as Map)
            if (actual.findAll { key, value -> !(key in ['build', 'preserve', 'states']) } != listing ||
                    actual.asset?.file != AssembleReleaseTask.artifactName(target, version) ||
                    actual.sourcesAsset?.file != AssembleReleaseTask.sourceArtifactName(target, version) ||
                    actual.asset?.kind != 'mod' || actual.sourcesAsset?.kind != 'mod-sources' ||
                    actual.asset?.target != target.id || actual.sourcesAsset?.target != target.id) {
                throw new IllegalStateException("${target.id}: publication differs from catalog")
            }
        }
    }

    static Map loadManifest(File bundleDirectory) {
        File manifestFile = new File(bundleDirectory, 'release-manifest.json')
        if (!manifestFile.isFile() || java.nio.file.Files.isSymbolicLink(manifestFile.toPath())) {
            throw new IllegalStateException('release-manifest.json is missing or unsafe')
        }
        Object parsed = new JsonSlurper().parse(manifestFile)
        if (!(parsed instanceof Map) || !(parsed.schemaVersion in [4, 5]) ||
                !(parsed.mode in ['tag', 'moved-tag', 'backfill', 'reconcile-tag', 'local']) ||
                !(parsed.version instanceof String) ||
                !CatalogTools.VERSION_PATTERN.matcher(parsed.version as String).matches() ||
                !(parsed.sourceCommit instanceof String) ||
                !(parsed.sourceCommit ==~ /[0-9a-f]{40}/) ||
                (parsed.mode == 'local' ? parsed.tagCommit != null : !(parsed.tagCommit ==~ /[0-9a-f]{40}/)) ||
                !(parsed.channel in ['release', 'beta', 'alpha']) ||
                !(parsed.prerelease instanceof Boolean) ||
                !(parsed.targets instanceof List) || !(parsed.assets instanceof List) ||
                !(parsed.serverPlugin instanceof Map) ||
                !(parsed.platforms instanceof Map) || !(parsed.releaseNotes instanceof Map)) {
            throw new IllegalStateException('unsupported release manifest')
        }
        Map manifest = CatalogTools.materialize(parsed) as Map
        if (manifest.schemaVersion == 5 && !(manifest.releasePlanDigest ==~ /[0-9a-f]{64}/)) {
            throw new IllegalStateException('Current release manifest requires a pinned release plan')
        }
        if (manifest.schemaVersion == 4 && (manifest.mode == 'local' || manifest.componentKind == 'plugin-only')) {
            throw new IllegalStateException('Legacy manifest cannot represent selected plugin-only or local preparation')
        }
        if (manifest.componentKind == 'plugin-only' && (manifest.targets != [] ||
                manifest.serverPlugin.publish != true || manifest.releaseNotes.text != '' ||
                (manifest.mode != 'local' && (manifest.mode != 'backfill' || manifest.existingRelease?.id == null)))) {
            throw new IllegalStateException('Invalid plugin-only release manifest')
        }
        if (manifest.pluginReplacement != null && manifest.releasePlanDigest == null) {
            throw new IllegalStateException('Plugin replacement requires a pinned release plan')
        }
        if (manifest.channel != ReleaseMetadata.channelFor(manifest.version) ||
                manifest.prerelease != (manifest.channel != 'release') ||
                manifest.targetCount != (manifest.targets as List).size() ||
                manifest.targetCount != (manifest.selectedTargetIds as List)?.size()) {
            throw new IllegalStateException('inconsistent release manifest classification or target count')
        }
        Set<String> names = [] as Set
        Map<String, Map> assets = [:]
        (manifest.assets as List).each { Object raw ->
            if (!(raw instanceof Map)) throw new IllegalStateException('invalid release asset')
            Map asset = raw as Map
            String fileName = asset.file?.toString()
            if (!safeFileName(fileName) || !names.add(fileName) ||
                    !(asset.kind in ['mod', 'mod-sources', 'server-plugin', 'server-plugin-sources']) ||
                    !(asset.size instanceof Number) ||
                    !(asset.sha1 ==~ /[0-9a-f]{40}/) || !(asset.sha256 ==~ /[0-9a-f]{64}/) ||
                    !(asset.sha512 ==~ /[0-9a-f]{128}/)) {
                throw new IllegalStateException("invalid or duplicate release asset: ${fileName}")
            }
            File file = new File(bundleDirectory, "assets/${fileName}")
            requireAsset(file, asset)
            if (StandaloneBackfill.supports(manifest.version) && manifest.mode == 'backfill' && asset.target == StandaloneBackfill.TARGET) {
                StandaloneBackfill.requireCandidate(file)
            }
            assets[fileName] = asset
        }
        boolean publishServer = manifest.serverPlugin.publish == true
        if (StandaloneBackfill.supports(manifest.version) && manifest.componentKind != 'plugin-only' && !manifest.releasePlanDigest) {
            throw new IllegalStateException('Standalone backfill requires a pinned plan')
        }
        int targetCount = (manifest.targets as List).size()
        int expectedAssets = targetCount * 2 + (publishServer ? 2 : 0)
        if (assets.size() != expectedAssets ||
                assets.values().count { it.kind == 'mod' } != targetCount ||
                assets.values().count { it.kind == 'mod-sources' } != targetCount ||
                assets.values().count { it.kind == 'server-plugin' } != (publishServer ? 1 : 0) ||
                assets.values().count { it.kind == 'server-plugin-sources' } != (publishServer ? 1 : 0)) {
            throw new IllegalStateException('release manifest contains an inconsistent component asset set')
        }
        File assetsDirectory = new File(bundleDirectory, 'assets')
        if (!assetsDirectory.isDirectory() || Files.isSymbolicLink(assetsDirectory.toPath()) ||
                (assetsDirectory.listFiles() as List<File>).any {
                    !it.isFile() || Files.isSymbolicLink(it.toPath()) || !assets.containsKey(it.name)
                } || assetsDirectory.listFiles().length != assets.size()) {
            throw new IllegalStateException('release asset directory contains missing or unexpected files')
        }
        Set<String> targetIds = [] as Set
        Set<String> targetHashes = [] as Set
        (manifest.targets as List).each { Object raw ->
            if (!(raw instanceof Map)) throw new IllegalStateException('invalid publication target')
            Map target = raw as Map
            Map asset = target.asset instanceof Map ? target.asset as Map : [:]
            Map sourcesAsset = target.sourcesAsset instanceof Map ? target.sourcesAsset as Map : [:]
            String fileName = asset.file?.toString()
            String sourcesFileName = sourcesAsset.file?.toString()
            if (!(target.id instanceof String) || !targetIds.add(target.id.toString()) ||
                    !(target.minecraftVersion instanceof String) ||
                    target.name != publicationName(manifest.version.toString(),
                            target.minecraftVersion.toString(), target.loader?.toString()) ||
                    target.versionNumber != manifest.version || target.channel != manifest.channel ||
                    !(target.loader in ['fabric', 'forge', 'neoforge']) ||
                    !(target.javaRelease instanceof Number) ||
                    (target.javaRelease as Number).intValue() <= 0 ||
                    (target.javaRelease as Number).doubleValue() !=
                            (target.javaRelease as Number).intValue() ||
                    !validPublicationGameVersions(target) ||
                    assets[fileName] != asset || asset.kind != 'mod' || asset.target != target.id ||
                    assets[sourcesFileName] != sourcesAsset ||
                    sourcesAsset.kind != 'mod-sources' || sourcesAsset.target != target.id ||
                    sourcesFileName != fileName?.replaceFirst(/\.jar$/, '-sources.jar') ||
                    !targetHashes.add(asset.sha512.toString())) {
                throw new IllegalStateException("invalid publication target: ${target.id}")
            }
        }
        if (targetIds != (manifest.selectedTargetIds as List).collect { it.toString() } as Set) {
            throw new IllegalStateException('selected target IDs differ from publication targets')
        }
        boolean pluginOnly = manifest.componentKind == 'plugin-only'
        if (!StandaloneBackfill.supports(manifest.version) || manifest.mode == 'local' || pluginOnly) {
            requirePublicationScope(manifest.version, manifest.channel, manifest.platforms,
                    manifest.targets, manifest.serverPlugin.publication, pluginOnly)
        }
        validateServerPlugin(manifest, assets)
        if (manifest.releasePlanDigest != null) {
            Map plan = ReleasePlan.load(new File(bundleDirectory, 'release-plan.json'))
            if (plan.serverState.any { key, value -> manifest.serverPlugin[key] != value } ||
                    plan.digest != manifest.releasePlanDigest || plan.sourceCommit != manifest.sourceCommit ||
                    plan.tagCommit != manifest.tagCommit || plan.tagObject != manifest.tagObject ||
                    plan.version != manifest.version || plan.mode != manifest.mode ||
                    plan.sourceBranch != manifest.sourceBranch ||
                    plan.requestedVersion != manifest.requestedVersion || plan.componentKind != manifest.componentKind ||
                    plan.components.collect { it.id }.toSet() !=
                    PublishPlatformsTask.publicationTargets(manifest).collect { it.id }.toSet() ||
                    manifest.preservedTargetIds != plan.components.findAll { it.preserve }.collect { it.id } ||
                    manifest.existingRelease != plan.existingRelease || manifest.preservedGithub != plan.preservedGithub ||
                    manifest.pluginReplacement != plan.pluginReplacement) {
                throw new IllegalStateException('Bundle differs from pinned release plan')
            }
            if (plan.tagObject != null && (manifest.serverPlugin.publish != false ||
                    manifest.serverPlugin.activeVersion != plan.serverState.activeVersion)) {
                throw new IllegalStateException('Standalone bundle changed the server plugin state')
            }
            plan.components.findAll { !it.build }.each { Map component ->
                if (assets[component.asset.file] != component.asset || assets[component.sourcesAsset.file] != component.sourcesAsset) {
                    throw new IllegalStateException('Preserved component hashes changed')
                }
            }
            plan.components.each { Map component ->
                Map published = PublishPlatformsTask.publicationTargets(manifest).find { it.id == component.id }
                if (component.findAll { key, value -> !(key in ['asset', 'sourcesAsset']) } !=
                        published.findAll { key, value -> !(key in ['asset', 'sourcesAsset']) }) {
                    throw new IllegalStateException('Component metadata differs from pinned plan')
                }
                if (component.build) {
                    File receiptFile = new File(bundleDirectory, "receipts/${component.id}.receipt.json")
                    if (!receiptFile.isFile() || Files.isSymbolicLink(receiptFile.toPath())) {
                        throw new IllegalStateException('Missing verified component receipt')
                    }
                    Map receipt = CatalogTools.materialize(new groovy.json.JsonSlurper().parse(receiptFile)) as Map
                    if (receipt.planDigest != plan.digest || receipt.sourceCommit != plan.sourceCommit ||
                            receipt.componentId != component.id || receipt.assets != [published.asset, published.sourcesAsset]) {
                        throw new IllegalStateException('Bundle bytes differ from verified component receipt')
                    }
                }
            }
            if (manifest.releaseNotes.text != (plan.release.notes ?: '') || manifest.platforms != plan.platforms ||
                    manifest.channel != plan.release.channel || manifest.prerelease != plan.release.prerelease) {
                throw new IllegalStateException('Release metadata differs from pinned plan')
            }
        }
        Map notes = manifest.releaseNotes as Map
        File notesFile = new File(bundleDirectory, notes.file?.toString() ?: '')
        if (notes.file != 'release-notes.md' || !notesFile.isFile() ||
                Files.isSymbolicLink(notesFile.toPath()) || !(notes.text instanceof String) ||
                ReleaseBundle.sha256(notesFile) != notes.sha256 ||
                notesFile.getText(StandardCharsets.UTF_8.name()) != notes.text) {
            throw new IllegalStateException('release notes are missing, unsafe, or inconsistent')
        }
        manifest
    }

    static boolean validPublicationGameVersions(Map target) {
        if (!(target.gameVersions instanceof List) || (target.gameVersions as List).isEmpty()) return false
        !target.containsKey('releaseStage') && !target.containsKey('runtimeVersion') &&
                target.id == "${target.loader}-${target.minecraftVersion}" &&
                target.gameVersions.first() == target.minecraftVersion &&
                target.gameVersions.size() == target.gameVersions.toSet().size() &&
                target.gameVersions.every { CatalogTools.stableMinecraftVersion(it) }
    }

    static boolean matchesPluginCoordinate(String expected, String version, String file, boolean preserved) {
        if (!version || !expected) return false
        if (version == expected && file == "nclskins-plugin-${version}.jar") return true
        if (!preserved || !CatalogTools.VERSION_PATTERN.matcher(expected).matches()) return false
        String buildOne = ServerPluginVersion.parse("pluginVersion=${expected}\npluginBuild=1\n")
        version == buildOne && file == "nclskins-plugin-${expected}.jar"
    }

    static void validateServerPlugin(Map manifest, Map<String, Map> assets) {
        Map server = manifest.serverPlugin as Map
        boolean declarative = manifest.schemaVersion == 5
        if ((declarative && (server.publish != (server.reason != 'mod-only') ||
                server.componentKind != server.reason || server.componentKind != manifest.componentKind)) ||
                !(server.publish instanceof Boolean) ||
                (declarative ? !(server.reason in ['mod-only', 'joint', 'plugin-only']) :
                !(server.reason in ['initial', 'server-change', 'stable-promotion', 'unchanged'])) ||
                !(server.activeVersion instanceof String) ||
                (!declarative && (!(server.currentFingerprint ==~ /[0-9a-f]{64}/) ||
                !(server.activeFingerprint ==~ /[0-9a-f]{64}/))) ||
                !(server.protocolIds instanceof List) || !(server.matrixId instanceof String) ||
                !(server.publications instanceof Map)) {
            throw new IllegalStateException('invalid server plugin release state')
        }
        if (server.publish != true) {
            if (server.artifact != null || server.sourcesArtifact != null || server.publication != null) {
                throw new IllegalStateException('unchanged server plugin must not contain artifacts')
            }
            return
        }
        Map publication = server.publication instanceof Map ? server.publication as Map : [:]
        Map artifact = server.artifact instanceof Map ? server.artifact as Map : [:]
        Map sources = server.sourcesArtifact instanceof Map ? server.sourcesArtifact as Map : [:]
        boolean preserved = (manifest.preservedTargetIds as List)?.contains('server-plugin') == true
        String publicationVersion = publication.versionNumber?.toString()
        String manifestVersion = manifest.version.toString()
        boolean validVersion = matchesPluginCoordinate(server.pluginVersion ?: manifestVersion,
                publicationVersion, artifact.file, preserved)
        if (validVersion) {
            String base = ServerPluginVersion.parts(publicationVersion).base
            validVersion = manifest.componentKind == 'plugin-only'
                    ? publicationVersion == manifest.requestedVersion && base == manifestVersion
                    : ServerPluginReleaseState.compareVersions(base, manifestVersion) <= 0
        }
        if (publication.id != 'server-plugin' || publication.kind != 'server-plugin' ||
                publication.name != "${publicationVersion}+universal" || !validVersion ||
                sources.file != artifact.file?.toString()?.replaceFirst(/\.jar$/, '-sources.jar') ||
                publication.channel != manifest.channel ||
                publication.environment != 'server' ||
                !(publication.loaders instanceof List) || (publication.loaders as List).isEmpty() ||
                (publication.loaders as List).size() != (publication.loaders as List).toSet().size() ||
                !(publication.loaders as List).every {
                    it in ['bukkit', 'spigot', 'paper', 'purpur', 'folia',
                           'velocity', 'bungeecord']
                } ||
                !(publication.gameVersions instanceof List) ||
                (publication.gameVersions as List).isEmpty() ||
                (publication.gameVersions as List).size() !=
                        (publication.gameVersions as List).toSet().size() ||
                !(publication.gameVersions as List).every {
                    it instanceof String && !it.isBlank()
                } ||
                publication.javaRelease != 17 ||
                !(publication.javaReleases instanceof List) ||
                (publication.javaReleases as List).isEmpty() ||
                !(publication.javaReleases as List).every { it instanceof Number } ||
                (publication.javaReleases as List).collect { (it as Number).intValue() } !=
                        (publication.javaReleases as List).collect {
                            (it as Number).intValue()
                        }.toSet().sort() ||
                !(publication.javaReleases as List).collect {
                    (it as Number).intValue()
                }.contains((publication.javaRelease as Number).intValue()) ||
                publication.asset != artifact || publication.sourcesAsset != sources ||
                assets[artifact.file?.toString()] != artifact || artifact.kind != 'server-plugin' ||
                assets[sources.file?.toString()] != sources || sources.kind != 'server-plugin-sources' ||
                !(publication.platforms instanceof Map) ||
                publication.platforms.modrinth.projectId == null ||
                publication.platforms.curseforge.projectId == null) {
            throw new IllegalStateException('invalid server plugin publication')
        }
    }

    static void requireAsset(File file, Map metadata) {
        if (!file.isFile() || java.nio.file.Files.isSymbolicLink(file.toPath())) {
            throw new IllegalStateException("release asset is missing or unsafe: ${file.name}")
        }
        if (file.length() != (metadata.size as Number).longValue() ||
                ReleaseBundle.sha256(file) != metadata.sha256 ||
                ReleaseBundle.sha512(file) != metadata.sha512 ||
                ReleaseBundle.sha1(file) != metadata.sha1) {
            throw new IllegalStateException("release asset checksum mismatch: ${file.name}")
        }
    }

    static Map classify(String platform, Map desired, List<Map> remoteEntries) {
        if (platform == 'curseforge') {
            return classifyCurseForgeTarget(desired, remoteEntries)
        }
        classifyPrimary(platform, desired, remoteEntries)
    }

    private static Map classifyPrimary(String platform, Map desired, List<Map> remoteEntries) {
        List<Map> coordinates = remoteEntries.findAll { Map remote ->
            normalizedName(platform, remote) == desired.name &&
                    normalizedChannel(platform, remote) == desired.channel
        }
        if (coordinates.size() > 1) {
            return [action: 'conflict', reason: 'multiple remote entries use the publication coordinate']
        }
        if (coordinates.size() == 1) {
            Map coordinate = coordinates.first()
            List<String> mismatches = metadataMismatches(platform, desired, coordinate)
            if (!mismatches.isEmpty()) {
                Set<String> mutable = platform == 'modrinth'
                        ? ['game versions differ', 'loader differs'] as Set<String>
                        : ['game versions differ'] as Set<String>
                boolean mutableOnly = mutable.containsAll(mismatches as Set<String>)
                boolean kindAllowsChanges = desired.kind == 'server-plugin' ||
                        (mismatches as Set<String>) ==
                                (['game versions differ'] as Set<String>)
                if (mutableOnly && kindAllowsChanges) {
                    return [action: 'update-metadata', reason: mismatches.join('; '),
                            remoteId: normalizedId(coordinate)]
                }
                return [action: 'conflict', reason: mismatches.join('; '), remoteId: normalizedId(coordinate)]
            }
            return [action: 'skip', reason: 'exact publication exists', remoteId: normalizedId(coordinate)]
        }

        Set<String> desiredGames = platformGameVersions(platform, desired) as Set<String>
        List<Map> overlapping = remoteEntries.findAll { Map remote ->
                    normalizedChannel(platform, remote) == desired.channel &&
                    normalizedVersion(platform, remote) == desired.versionNumber &&
                    !normalizedGames(platform, remote).intersect(desiredGames).isEmpty() &&
                    loadersOverlap(platform, remote, desired)
        }
        overlapping.isEmpty()
                ? [action: 'upload', reason: 'publication is missing']
                : [action: 'conflict', reason: 'overlapping publication uses another coordinate']
    }

    static Map classifyCurseForgeTarget(Map desired, List<Map> remoteEntries) {
        List<Map> parents = remoteEntries.findAll { !curseForgeChild(it) }
        Map parentState = classifyPrimary('curseforge', desired, parents)
        Map sourcesAsset = desired.sourcesAsset instanceof Map ? desired.sourcesAsset as Map : [:]
        String sourcesName = sourcesAsset.file?.toString()
        List<Map> namedSources = remoteEntries.findAll {
            it.fileName?.toString() == sourcesName
        }
        if (parentState.action in ['upload', 'conflict']) {
            if (parentState.action == 'upload' && !namedSources.isEmpty()) {
                return [action: 'conflict', reason: 'orphan sources file exists without its parent']
            }
            return parentState
        }

        String parentId = parentState.remoteId?.toString()
        List<Map> sourceLikeChildren = remoteEntries.findAll { Map remote ->
            curseForgeParentId(remote) == parentId &&
                    remote.fileName?.toString()?.endsWith('-sources.jar')
        }
        if (namedSources.size() > 1 || sourceLikeChildren.size() > 1) {
            return [action: 'conflict', reason: 'multiple sources files use the parent coordinate',
                    remoteId: parentId]
        }
        boolean exactSources = false
        if (namedSources.size() == 1) {
            Map source = namedSources.first()
            if (curseForgeParentId(source) != parentId) {
                return [action: 'conflict', reason: 'sources file uses another parent',
                        remoteId: parentId]
            }
            if (normalizedHash('curseforge', source) != sourcesAsset.sha1) {
                return [action: 'conflict', reason: 'sources file hash differs',
                        remoteId: parentId]
            }
            if (sourceLikeChildren.size() != 1 || sourceLikeChildren.first() != source) {
                return [action: 'conflict', reason: 'sources filename differs',
                        remoteId: parentId]
            }
            exactSources = true
        } else if (!sourceLikeChildren.isEmpty()) {
            return [action: 'conflict', reason: 'sources filename differs', remoteId: parentId]
        }

        if (parentState.action == 'update-metadata') {
            return [action: exactSources ? 'update-metadata' : 'update-metadata-and-source',
                    reason: parentState.reason, remoteId: parentId]
        }
        exactSources
                ? [action: 'skip', reason: 'exact production/source publication exists',
                   remoteId: parentId]
                : [action: 'upload-source', reason: 'sources child is missing',
                   remoteId: parentId]
    }

    static List<String> metadataMismatches(String platform, Map desired, Map remote) {
        List<String> mismatches = []
        if (normalizedVersion(platform, remote) != desired.versionNumber) {
            mismatches.add('version number differs')
        }
        Set expectedGames = desired.historicalFabricListing == true && desired.id == 'fabric-26.4' &&
                StandaloneBackfill.supports(desired.versionNumber) ?
                (platform == 'curseforge' ? ['26.4-snapshot', '26.4'] : ['26.4-pre-3', '26.4-rc-1', '26.4-rc-2', '26.4']) as Set :
                platformGameVersions(platform, desired) as Set
        if (normalizedGames(platform, remote) != expectedGames) {
            mismatches.add('game versions differ')
        }
        if (normalizedLoaders(platform, remote) != expectedRemoteLoaders(platform, desired)) {
            mismatches.add('loader differs')
        }
        if (platform == 'modrinth' && desired.kind != 'server-plugin' &&
                remote.environment?.toString() != 'client_only_server_optional') {
            mismatches.add('environment differs')
        }
        if (normalizedDependencies(platform, remote) != desiredDependencies(platform, desired)) {
            mismatches.add('dependencies differ')
        }
        String actualFile = normalizedFileName(platform, remote)
        if (actualFile != desired.asset.file) mismatches.add('filename differs')
        String actualHash = normalizedHash(platform, remote)
        String expectedHash = platform == 'modrinth' ? desired.asset.sha512 : desired.asset.sha1
        if (actualHash == null || actualHash != expectedHash) mismatches.add('file hash differs')
        if (platform == 'modrinth') {
            List<Map> files = remote.files instanceof List
                    ? (remote.files as List).findAll { it instanceof Map } as List<Map> : []
            Map sourcesAsset = desired.sourcesAsset instanceof Map ? desired.sourcesAsset as Map : [:]
            Set<String> expectedFiles = [desired.asset.file?.toString(), sourcesAsset.file?.toString()] as Set<String>
            Set<String> actualFiles = files.collect { it.filename?.toString() } as Set<String>
            if (files.size() != 2 || actualFiles != expectedFiles) mismatches.add('file set differs')
            List<Map> sourceFiles = files.findAll { it.file_type == 'sources-jar' }
            if (sourceFiles.size() != 1 || sourceFiles.first().filename != sourcesAsset.file) {
                mismatches.add('sources filename or type differs')
            } else if (((sourceFiles.first().hashes as Map)?.sha512?.toString()) != sourcesAsset.sha512) {
                mismatches.add('sources file hash differs')
            }
        }
        mismatches
    }

    static Map modrinthMetadata(Map manifest, Map target) {
        [
                name          : target.name,
                version_number: target.versionNumber,
                changelog     : manifest.releaseNotes.text,
                dependencies  : (target.dependencies.modrinth as List).collect {
                    [project_id: it.projectId, dependency_type: it.type]
                },
                game_versions : platformGameVersions('modrinth', target),
                version_type  : target.channel,
                loaders       : desiredLoaders(target) as List,
                featured      : false,
                status        : 'listed',
                project_id    : manifest.platforms.modrinth.projectId,
                file_parts    : ['file', 'sources'],
                primary_file  : 'file',
                file_types    : [sources: 'sources-jar'],
                environment   : target.kind == 'server-plugin'
                        ? 'server_only' : 'client_only_server_optional'
        ]
    }

    private static List<String> platformGameVersions(String platform, Map target) {
        if (target.kind == 'server-plugin' ? !target.gameVersions.every { CatalogTools.stableMinecraftVersion(it) } :
                !validPublicationGameVersions(target)) {
            throw new IllegalStateException("${target.id}: invalid ${platform} game versions")
        }
        target.gameVersions as List<String>
    }

    static Map curseForgeMetadata(Map manifest, Map target) {
        List<String> gameVersionNames = new ArrayList<>(platformGameVersions('curseforge', target))
        if (target.kind == 'server-plugin') {
            gameVersionNames.add('Server')
        } else {
            gameVersionNames.add(loaderDisplayName(target.loader.toString()))
            gameVersionNames.addAll(['Client', 'Server'])
        }
        desiredCurseForgeJavaReleases(target).sort().each { int release ->
            gameVersionNames.add("Java ${release}".toString())
        }
        Map metadata = [
                changelog               : manifest.releaseNotes.text,
                changelogType           : 'markdown',
                displayName             : target.name,
                gameVersionNames        : gameVersionNames,
                releaseType             : target.channel,
                isMarkedForManualRelease: false
        ]
        List<Map> relations = (target.dependencies.curseforge as List).collect {
            [slug: it.slug, projectID: (it.projectId as Number).intValue(),
             type: it.type == 'required' ? 'requiredDependency' : 'optionalDependency']
        }
        if (!relations.isEmpty()) metadata.relations = [projects: relations]
        metadata
    }

    static Map curseForgeSourcesMetadata(Map manifest, Map target, String parentFileId) {
        long parent
        try {
            parent = Long.parseLong(parentFileId)
        } catch (NumberFormatException error) {
            throw new IllegalStateException("invalid CurseForge parent file ID: ${parentFileId}", error)
        }
        [
                changelog               : manifest.releaseNotes.text,
                changelogType           : 'markdown',
                displayName             : "${target.name} sources".toString(),
                parentFileID            : parent,
                releaseType             : target.channel,
                isMarkedForManualRelease: false
        ]
    }

    static byte[] multipart(List<Map> parts, String boundary) {
        ByteArrayOutputStream output = new ByteArrayOutputStream()
        parts.each { Map part ->
            output.write("--${boundary}\r\n".getBytes(StandardCharsets.US_ASCII))
            String disposition = "Content-Disposition: form-data; name=\"${quote(part.name)}\""
            if (part.filename != null) disposition += "; filename=\"${quote(part.filename)}\""
            output.write("${disposition}\r\n".getBytes(StandardCharsets.UTF_8))
            output.write("Content-Type: ${part.contentType}\r\n\r\n".getBytes(StandardCharsets.US_ASCII))
            output.write(part.bytes as byte[])
            output.write('\r\n'.getBytes(StandardCharsets.US_ASCII))
        }
        output.write("--${boundary}--\r\n".getBytes(StandardCharsets.US_ASCII))
        output.toByteArray()
    }

    static Set<Map> desiredDependencies(String platform, Map desired) {
        (desired.dependencies[platform] as List).collect { Map dependency ->
            [id: dependency.projectId.toString(), type: dependency.type.toString()]
        } as Set<Map>
    }

    static Set<Map> normalizedDependencies(String platform, Map remote) {
        if (platform == 'modrinth') {
            if (!(remote.dependencies instanceof List)) return [] as Set<Map>
            return (remote.dependencies as List).findAll { it instanceof Map && it.project_id != null }
                    .collect { [id: it.project_id.toString(), type: it.dependency_type.toString()] } as Set<Map>
        }
        if (!(remote.dependencies instanceof List)) return [] as Set<Map>
        (remote.dependencies as List).findAll { it instanceof Map && it.modId != null }
                .collect {
                    int relation = (it.relationType as Number).intValue()
                    [id: it.modId.toString(), type: relation == 3 ? 'required' : relation == 2 ? 'optional' : "other-${relation}"]
                } as Set<Map>
    }

    static String normalizedName(String platform, Map remote) {
        (platform == 'modrinth' ? remote.name : remote.displayName)?.toString() ?: ''
    }

    static String normalizedVersion(String platform, Map remote) {
        (platform == 'modrinth' ? remote.version_number : versionFromName(normalizedName(platform, remote)))?.toString()
    }

    static String versionFromName(String name) {
        int separator = name.indexOf('+')
        if (separator >= 0) return name.substring(0, separator)
        int space = name.lastIndexOf(' ')
        String trailing = space < 0 ? name : name.substring(space + 1)
        CatalogTools.VERSION_PATTERN.matcher(trailing).matches() ? trailing : name
    }

    static String normalizedChannel(String platform, Map remote) {
        Object raw = platform == 'modrinth' ? remote.version_type : remote.releaseType
        if (platform == 'curseforge' && raw instanceof Number) {
            return [1: 'release', 2: 'beta', 3: 'alpha'][(raw as Number).intValue()]
        }
        raw?.toString()?.toLowerCase(Locale.ROOT)
    }

    static Set<String> normalizedGames(String platform, Map remote) {
        Object raw = platform == 'modrinth' ? remote.game_versions : remote.gameVersions
        if (!(raw instanceof List)) return [] as Set<String>
        Set<String> values = (raw as List).collect { it.toString() } as Set<String>
        if (platform == 'curseforge') {
            values = values.findAll {
                String normalized = it.toLowerCase(Locale.ROOT)
                !(normalized in ['fabric', 'forge', 'neoforge', 'paper', 'purpur',
                                  'velocity', 'bungeecord', 'client', 'server']) &&
                        !(normalized ==~ /java\s+[0-9]+/)
            } as Set<String>
        }
        values
    }

    static Set<Integer> desiredJavaReleases(Map desired) {
        desired.javaReleases instanceof List
                ? (desired.javaReleases as List).collect { (it as Number).intValue() } as Set<Integer>
                : [(desired.javaRelease as Number).intValue()] as Set<Integer>
    }

    static Set<Integer> desiredCurseForgeJavaReleases(Map desired) {
        desired.kind == 'server-plugin'
                ? [(desired.javaRelease as Number).intValue()] as Set<Integer>
                : desiredJavaReleases(desired)
    }

    static String publicationName(String version, String minecraftVersion, String loader) {
        "${version}+${minecraftVersion}-${loader}".toString()
    }

    static Set<String> normalizedLoaders(String platform, Map remote) {
        if (platform == 'modrinth') {
            return remote.loaders instanceof List
                    ? (remote.loaders as List).collect { it.toString() } as Set<String> : [] as Set<String>
        }
        Set<String> values = remote.gameVersions instanceof List
                ? (remote.gameVersions as List).collect { it.toString().toLowerCase(Locale.ROOT) } as Set<String>
                : [] as Set<String>
        ['fabric', 'forge', 'neoforge', 'paper', 'purpur', 'velocity', 'bungeecord']
                .findAll { values.contains(it) } as Set<String>
    }

    static Set<String> desiredLoaders(Map desired) {
        desired.loaders instanceof List
                ? (desired.loaders as List).collect { it.toString() } as Set<String>
                : [desired.loader.toString()] as Set<String>
    }

    static Set<String> expectedRemoteLoaders(String platform, Map desired) {
        platform == 'curseforge' && desired.kind == 'server-plugin'
                ? [] as Set<String> : desiredLoaders(desired)
    }

    static boolean loadersOverlap(String platform, Map remote, Map desired) {
        Set<String> expected = expectedRemoteLoaders(platform, desired)
        expected.isEmpty() || !normalizedLoaders(platform, remote).intersect(expected).isEmpty()
    }

    static String normalizedFileName(String platform, Map remote) {
        if (platform == 'curseforge') return remote.fileName?.toString()
        if (!(remote.files instanceof List)) return null
        List<Map> primary = (remote.files as List).findAll { it instanceof Map && it.primary == true } as List<Map>
        primary.size() == 1 ? primary.first().filename?.toString() : null
    }

    static String normalizedHash(String platform, Map remote) {
        if (platform == 'modrinth') {
            if (!(remote.files instanceof List)) return null
            List<Map> primary = (remote.files as List).findAll {
                it instanceof Map && it.primary == true
            } as List<Map>
            return primary.size() == 1
                    ? ((primary.first().hashes as Map)?.sha512?.toString()) : null
        }
        if (!(remote.hashes instanceof List)) return null
        Map sha1 = (remote.hashes as List).find { it instanceof Map && (it.algo as Number)?.intValue() == 1 } as Map
        sha1?.value?.toString()
    }

    static String normalizedId(Map remote) {
        remote.id?.toString()
    }

    static boolean curseForgeChild(Map remote) {
        curseForgeParentId(remote) != null
    }

    static String curseForgeParentId(Map remote) {
        Object raw = remote.parentProjectFileId
        if (raw == null || raw.toString() == '0') return null
        raw.toString()
    }

    static String loaderDisplayName(String loader) {
        [fabric: 'Fabric', forge: 'Forge', neoforge: 'NeoForge'][loader]
    }

    static boolean safeFileName(String name) {
        name != null && !name.isBlank() && !name.contains('/') && !name.contains('\\') &&
                !name.startsWith('.') && name.endsWith('.jar')
    }

    private static String quote(Object value) {
        value.toString().replace('\\', '\\\\').replace('"', '\\"')
    }

    private PublicationSupport() {}
}
