package com.naocraftlab.skins.buildlogic

final class StandaloneBackfill {
    static final String VERSION = '1.3.2'
    static final String BETA_VERSION = '1.4.0-beta.4'
    static final String TARGET = 'neoforge-26.4'
    static final String FILE = 'nclskins-1.3.2+26.4-neoforge.jar'
    static final String DISCLOSURE = 'Standalone NCL Skins for NeoForge 26.4. Compatibility with CPM, FancyMenu, WaveyCapes and YACL has not been verified.'
    static final String TAG = 'c2f9ce8dfdcb6c11773efb818d6924bc82ada629'
    static final String COMMIT = '367c5bb248f727fd70a3bc7a0abf7122c3c471c3'
    private static final Map IDENTITIES = [
            (VERSION): [tag: TAG, commit: COMMIT, releaseId: 466518979, branch: 'main', prerelease: false],
            (BETA_VERSION): [tag: '61096c49c109d486a40218aa445a0c29adc1efac',
                    commit: '8689f49076371d3fab418f1fc5f3f80fd4069dfa', releaseId: 466914300,
                    branch: 'release/1.4.0', prerelease: true]
    ].asImmutable()

    static boolean supports(Object version) {
        IDENTITIES.containsKey(version)
    }

    static String branch(String version) {
        IDENTITIES[version]?.branch
    }

    static void requireCandidate(File jar) {
        String expected = [(FILE): '44f155d2373cc98abc7664d756daa422ca82bc12e227574353973a42a8428593',
                (FILE.replace('.jar','-sources.jar')): '902cce435dd0dca27f16b1a84c6f404536b991ff3b9415b33c9e8ff293f20b47',
                'nclskins-1.4.0-beta.4+26.4-neoforge.jar': '70828b28039289c2b4a19217ded7819b94c1c5feb82757fde382b47807d0eb02',
                'nclskins-1.4.0-beta.4+26.4-neoforge-sources.jar': 'e37efbfdc0de97566cd1cbea280e6c1d5fc22462424e8faed81a37c1cebfc999'][jar.name]
        String digest = new java.util.zip.ZipFile(jar).withCloseable { archive ->
            String entries = archive.entries().findAll { !it.directory }.sort { it.name }.collect { entry ->
                def entryDigest = java.security.MessageDigest.getInstance('SHA-256')
                archive.getInputStream(entry).withCloseable { input ->
                    new java.security.DigestInputStream(input, entryDigest).transferTo(OutputStream.nullOutputStream())
                }
                String hash = entryDigest.digest().encodeHex().toString()
                "${hash}  ${entry.name}\n"
            }.join('')
            CatalogTools.sha256(entries.getBytes('UTF-8'))
        }
        if (digest != expected) throw new IllegalStateException("Standalone candidate contents differ from verified release candidate ${jar.name}")
    }

    static Map historicalAssets(String version = VERSION) {
        if (!supports(version)) throw new IllegalArgumentException('Not a standalone backfill version')
        StandaloneBackfill.getResourceAsStream("/release/${version}-historical-assets.json").withCloseable { stream ->
            new groovy.json.JsonSlurper().parse(stream) as Map
        }
    }

    static void requireIdentity(Map release, String tagObject, String commit, String version = VERSION) {
        Map identity = IDENTITIES[version]
        if (identity == null || tagObject != identity.tag || commit != identity.commit || release?.id != identity.releaseId ||
                release.name != "NCL Skins ${version}" || release.prerelease != identity.prerelease ||
                !(release.body instanceof String) || CatalogTools.sha256(release.body.getBytes('UTF-8')) !=
                '676ed754af70e7c035657918921988034b6924ded48f7ee6e262fb3c07ff862b') {
            throw new IllegalStateException('Standalone backfill: historical release identity changed')
        }
    }

    static void requirePlan(Map plan) {
        if (!supports(plan.version) || plan.mode == 'local') return
        String version = plan.version
        String file = "nclskins-${version}+26.4-neoforge.jar".toString()
        boolean beta = version == BETA_VERSION
        requireIdentity(plan.existingRelease as Map, plan.tagObject as String, plan.tagCommit as String, version)
        List<Map> historical = plan.preservedGithub.findAll { it.file != file }.sort { it.file }
        Map original = historicalAssets(version)
        Map target = plan.components.find { it.id == TARGET }
        List<Map> others = plan.components.findAll { it.id != TARGET }
        boolean changed = others.any { c ->
            Map expected = original[c.id]
            Map github = historical.find { it.file == c.asset.file }
            !expected || expected.file != c.asset.file || expected.sha256 != c.asset.sha256 ||
                    expected.sha256 != github?.sha256 || expected.github != github?.id ||
                    expected.sourceSha256 != c.sourcesAsset.sha256 ||
                    expected.file.replace('.jar', '-sources.jar') != c.sourcesAsset.file ||
                    expected.modrinth != c.states.modrinth.remoteId || expected.curseforge != c.states.curseforge.remoteId
        }
        if (plan.release?.version != version || plan.release.channel != (beta ? 'beta' : 'release') || plan.release.prerelease != beta ||
                plan.existingRelease.body != '## Mod Changelog\n\n' + plan.release.notes ||
                plan.components.any { it.id == 'fabric-26.4' ? it.historicalFabricListing != true : it.containsKey('historicalFabricListing') } ||
                changed || others*.id.toSet() != original.keySet() || historical.size() != original.size() ||
                plan.platforms != [modrinth: [projectId: 'axxWLWkK', slug: 'nclskins'], curseforge: [projectId: 1637371, slug: 'nclskins']] ||
                plan.components.any { it.platforms != null } || plan.mode != 'backfill' || plan.componentKind != 'mod-only' ||
                plan.requestedVersion != version || plan.sourceBranch != branch(version) || plan.serverState.reason != 'mod-only' ||
                plan.serverState.publish != false || plan.serverState.pluginVersion != '1.2.0.2' || plan.serverState.activeVersion != '1.2.0' ||
                plan.buildPlugin != false || plan.pluginReplacement != null ||
                plan.components.size() != original.size() + 1 || target?.asset?.file != file ||
                target.sourcesAsset?.file != file.replace('.jar', '-sources.jar') ||
                target.name != "${version}+26.4-neoforge" || target.versionNumber != version ||
                target.channel != (beta ? 'beta' : 'release') ||
                target.loader != 'neoforge' || target.gameVersions != ['26.4'] || target.releaseNotes != DISCLOSURE ||
                target.dependencies != [modrinth: [[projectId: 'bTTf2DEw', type: 'optional']],
                        curseforge: [[projectId: 560832, slug: 'sqlite-jdbc', type: 'optional']]] ||
                plan.buildTargetIds != (target.build ? [TARGET] : []) ||
                others*.asset*.file.toSet() != historical*.file.toSet() || others.any { c ->
                    c.id == 'server-plugin' || c.build != false || c.preserve != true ||
                            c.states.modrinth.action != 'skip' || !(c.states.curseforge.action in (beta ? ['skip'] : ['skip', 'upload-source']))
                } || !(target.states.modrinth.action in ['skip','upload']) ||
                !(target.states.curseforge.action in ['skip','upload','upload-source']) ||
                (target.preserve && target.states.curseforge.action != 'skip')) {
            throw new IllegalStateException('Standalone backfill exceeds the approved scope')
        }
    }

    private StandaloneBackfill() {}
}
