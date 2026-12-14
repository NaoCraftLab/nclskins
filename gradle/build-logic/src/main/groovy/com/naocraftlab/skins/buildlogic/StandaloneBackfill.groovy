package com.naocraftlab.skins.buildlogic

final class StandaloneBackfill {
    static final String VERSION = '1.3.2'
    static final String TARGET = 'neoforge-26.4'
    static final String FILE = 'nclskins-1.3.2+26.4-neoforge.jar'
    static final String DISCLOSURE = 'Standalone NCL Skins for NeoForge 26.4. Compatibility with CPM, FancyMenu, WaveyCapes and YACL has not been verified.'
    static final String TAG = 'c2f9ce8dfdcb6c11773efb818d6924bc82ada629'
    static final String COMMIT = '367c5bb248f727fd70a3bc7a0abf7122c3c471c3'

    static void requireCandidate(File jar) {
        String expected = [(FILE): '44f155d2373cc98abc7664d756daa422ca82bc12e227574353973a42a8428593',
                (FILE.replace('.jar','-sources.jar')): '902cce435dd0dca27f16b1a84c6f404536b991ff3b9415b33c9e8ff293f20b47'][jar.name]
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

    static Map historicalAssets() {
        StandaloneBackfill.getResourceAsStream('/release/1.3.2-historical-assets.json').withCloseable { stream ->
            new groovy.json.JsonSlurper().parse(stream) as Map
        }
    }

    static void requireIdentity(Map release, String tagObject, String commit) {
        if (tagObject != TAG || commit != COMMIT || release?.id != 466518979 ||
                release.name != 'NCL Skins 1.3.2' || release.prerelease != false ||
                !(release.body instanceof String) || CatalogTools.sha256(release.body.getBytes('UTF-8')) !=
                '676ed754af70e7c035657918921988034b6924ded48f7ee6e262fb3c07ff862b') {
            throw new IllegalStateException('Standalone backfill: historical release identity changed')
        }
    }

    static void requirePlan(Map plan) {
        if (plan.version != VERSION) return
        requireIdentity(plan.existingRelease as Map, plan.tagObject as String, plan.tagCommit as String)
        List<Map> historical = plan.preservedGithub.findAll { it.file != FILE }.sort { it.file }
        Map original = historicalAssets()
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
        if (plan.release?.version != VERSION || plan.release.channel != 'release' || plan.release.prerelease != false ||
                plan.existingRelease.body != '## Mod Changelog\n\n' + plan.release.notes ||
                plan.components.any { it.id == 'fabric-26.4' ? it.historicalFabricListing != true : it.containsKey('historicalFabricListing') } ||
                changed || others*.id.toSet() != original.keySet() || historical.size() != original.size() ||
                plan.platforms != [modrinth: [projectId: 'axxWLWkK', slug: 'nclskins'], curseforge: [projectId: 1637371, slug: 'nclskins']] ||
                plan.components.any { it.platforms != null } || plan.mode != 'backfill' || plan.serverState.reason != 'mod-only' || plan.serverState.publish != false ||
                plan.serverState.sourceCommit != COMMIT || plan.buildPlugin != false || plan.pluginReplacement != null ||
                plan.components.size() != original.size() + 1 || target?.asset?.file != FILE ||
                target.sourcesAsset?.file != FILE.replace('.jar', '-sources.jar') ||
                target.name != '1.3.2+26.4-neoforge' || target.versionNumber != VERSION ||
                target.loader != 'neoforge' || target.gameVersions != ['26.4'] || target.releaseNotes != DISCLOSURE ||
                target.dependencies != [modrinth: [[projectId: 'bTTf2DEw', type: 'optional']],
                        curseforge: [[projectId: 560832, slug: 'sqlite-jdbc', type: 'optional']]] ||
                plan.buildTargetIds != (target.build ? [TARGET] : []) ||
                others*.asset*.file.toSet() != historical*.file.toSet() || others.any { c ->
                    c.id == 'server-plugin' || c.build != false || c.preserve != true ||
                            c.states.modrinth.action != 'skip' || !(c.states.curseforge.action in ['skip','upload-source'])
                } || !(target.states.modrinth.action in ['skip','upload']) ||
                !(target.states.curseforge.action in ['skip','upload','upload-source']) ||
                (target.preserve && target.states.curseforge.action != 'skip')) {
            throw new IllegalStateException('Standalone backfill exceeds the approved scope')
        }
    }

    private StandaloneBackfill() {}
}
