package com.naocraftlab.skins.buildlogic

import groovy.json.JsonSlurper
import org.junit.jupiter.api.Test
import static org.junit.jupiter.api.Assertions.*

class MinimumStackTest {
    private final File root = new File('../..').canonicalFile
    private final Map catalog = CatalogTools.loadCatalog(root)

    @Test void exactPinsDoNotFloatOrAdmitDifferentGameFamilies() {
        Map pins = [
                'fabric-1.20.1': ['0.16.0', '0.83.0+1.20.1'], 'forge-1.20.1': ['47.2.29', null],
                'fabric-1.21.1': ['0.16.0', '0.102.0+1.21.1'], 'neoforge-1.21.1': ['21.1.22', null],
                'fabric-1.21.11': ['0.17.3', '0.139.5+1.21.11'], 'neoforge-1.21.11': ['21.11.0-beta', null],
                'fabric-26.1': ['0.18.4', '0.144.0+26.1'], 'neoforge-26.1': ['26.1.0.1-beta', null],
                'fabric-26.2': ['0.19.2', '0.152.1+26.2'], 'neoforge-26.2': ['26.2.0.0-beta', null],
                'fabric-26.3': ['0.19.3', '0.160.5+26.3'], 'neoforge-26.3': ['26.3.0.0-beta', null],
                'fabric-26.4': ['0.20.1', '0.169.3+26.4'], 'neoforge-26.4': ['26.4.0.19-beta', null]]
        pins.each { id, expected ->
            def loader = CatalogTools.selectTarget(catalog, id).loader
            assertEquals(expected, [loader.version, loader.apiVersion], id)
        }
        assertEquals('0.5.4', CatalogTools.selectTarget(catalog, 'fabric-26.2').loader.mixinExtrasVersion)
    }

    @Test void rejectWrongApiEvenWithMatchingPredicate() {
        Map target = CatalogTools.selectTarget(catalog, 'fabric-26.2')
        ['0.152.+', '0.152.1+26.3'].each { version ->
            target.loader.apiVersion = version
            target.loader.apiPredicate = '>=' + version
            assertThrows(IllegalArgumentException) { CatalogTools.validate(root, catalog) }
        }
    }

    @Test void finalCompileReferencesRejectSelfReferencesAndUnapprovedExactPins() {
        ['fabric', 'neoforge'].each { loader ->
            Map target = CatalogTools.selectTarget(catalog, loader + '-26.4')
            assertEquals(target.id, CatalogTools.optionalCompileTargetId(catalog, target, 'fancymenu'))
            assertEquals(target.id, CatalogTools.optionalCompileTargetId(catalog, target, 'yet_another_config_lib_v3'))
            assertEquals(loader + '-26.3', CatalogTools.optionalCompileTargetId(catalog, target, 'waveycapes'))
            [target.id, loader + '-26.3', [exact: 'wrongpin'], null].each { value ->
                target.compileOnlyOptionalReferences.fancymenu = value
                assertThrows(IllegalArgumentException) { CatalogTools.optionalCompileTargetId(catalog, target, 'fancymenu') }
            }
        }
    }

    @Test void familyPinsAndManifestAreIndependentOfCompanionRequirements() {
        def stable = CatalogTools.targetRuntimeSpecs(CatalogTools.selectTarget(catalog, 'fabric-26.1'))
        assertEquals(['0.18.4'] * 3, stable*.loaderVersion)
        assertEquals(['0.144.0+26.1'] * 3, stable*.apiVersion)
        assertEquals(['26.1.0.1-beta', '26.1.1.0-beta', '26.1.2.0-beta'],
                CatalogTools.targetRuntimeSpecs(CatalogTools.selectTarget(catalog, 'neoforge-26.1'))*.loaderVersion)
        def family = CatalogTools.targetRuntimeSpecs(CatalogTools.selectTarget(catalog, 'fabric-26.4'))
        assertEquals(['0.169.3+26.4', '0.169.5+26.4.1'], family*.apiVersion)
        assertEquals(['22.0.0-rc.1', '22.0.0-rc.2'], family*.modMenuVersion)
        assertFalse(family.last().developmentOnly)
        assertEquals(['26.4.0.19-beta', '26.4.1.0-beta'],
                CatalogTools.targetRuntimeSpecs(CatalogTools.selectTarget(catalog, 'neoforge-26.4'))*.loaderVersion)
        Map fabric = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        Map fabricMeta = new JsonSlurper().parseText(MetadataRenderer.fabric(catalog, fabric, '1.3.5'))
        assertEquals('>=0.20.0', fabricMeta.depends.fabricloader)
        assertEquals('>=0.168.1+26.4', fabricMeta.depends['fabric-api'])
        Map neo = CatalogTools.selectTarget(catalog, 'neoforge-26.4')
        assertTrue(MetadataRenderer.neoforge(catalog, neo, '1.3.5').contains('versionRange="[26.4.0.0-beta,)"'))
        catalog.targets.each { target ->
            if (target.loader.id == 'fabric') {
                def meta = new JsonSlurper().parseText(MetadataRenderer.fabric(catalog, target, '1.4.0'))
                assertEquals(['fabricloader', 'fabric-api', 'minecraft', 'java'] as Set, meta.depends.keySet())
                assertEquals(target.loader.predicate, meta.depends.fabricloader)
                assertEquals(target.loader.apiPredicate, meta.depends['fabric-api'])
                assertFalse(meta.suggests.containsKey('fancymenu'))
                assertEquals('*', meta.suggests.cpm)
                assertEquals('>=3.36.0.3', meta.suggests['sqlite-jdbc'])
                assertFalse(meta.suggests.containsKey('sqlite_jdbc'))
            } else {
                String toml = target.loader.id == 'forge' ? MetadataRenderer.forge(catalog, target, '1.4.0') :
                        MetadataRenderer.neoforge(catalog, target, '1.4.0')
                assertTrue(toml.contains('versionRange="' + target.loader.predicate + '"'))
                assertEquals(target.loader.id == 'forge', toml.contains('modId="fancymenu"'))
                assertTrue(toml.readLines().findAll { it.startsWith('versionRange=') }.every { it.endsWith(',)"') })
            }
        }
    }

    @Test void explicitDescriptorFloorCannotExceedTheBuildOrChangeItsGameFamily() {
        Map fabric = CatalogTools.selectTarget(catalog, 'fabric-26.4')
        assertFalse(CatalogTools.validLoaderDeclaration('fabric', fabric.loader + [minimumVersion: '0.21.0']))
        assertFalse(CatalogTools.validFabricApi(fabric.loader + [minimumApiVersion: '0.169.0+26.3',
                apiPredicate: '>=0.169.0+26.3'], '26.4'))
        Map neo = CatalogTools.selectTarget(catalog, 'neoforge-26.4')
        ['26.4.0.35-beta', '26.4.1.0-beta'].each { invalid ->
            assertFalse(CatalogTools.validLoaderDeclaration('neoforge', neo.loader + [minimumVersion: invalid]))
        }
    }
}