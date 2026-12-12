package com.naocraftlab.skins.buildlogic

import groovy.json.JsonSlurper

final class ReleaseSelection {
    static Map selectMovedTag(
            File repository, Map catalog, String releaseTag, String oldRef, String mainRef) {
        if (!CatalogTools.VERSION_PATTERN.matcher(releaseTag ?: '').matches()) {
            throw new IllegalArgumentException("Invalid moved release tag ${releaseTag}")
        }
        if (!(oldRef ==~ /[0-9a-f]{40}/) || oldRef == '0' * 40) {
            throw new IllegalArgumentException('Moved release tag requires an exact 40-character old commit')
        }
        String oldCommit = git(repository, ['rev-parse', "${oldRef}^{commit}"]).trim()
        String newCommit = git(repository, ['rev-parse', "${releaseTag}^{commit}"]).trim()
        String mainCommit = git(repository, ['rev-parse', "${mainRef}^{commit}"]).trim()
        if (oldCommit == newCommit) {
            throw new IllegalStateException('Moved release tag old and new commits are identical')
        }
        git(repository, ['merge-base', '--is-ancestor', oldCommit, newCommit])
        git(repository, ['merge-base', '--is-ancestor', newCommit, mainCommit])
        List<String> firstParent = git(repository, ['rev-list', '--first-parent', newCommit])
                .readLines().findAll { !it.isBlank() }
        if (!firstParent.contains(oldCommit)) {
            throw new IllegalStateException('Moved release tag old commit is not on the new commit first-parent history')
        }
        String oldVersion = git(repository, [
                'show', "${oldCommit}:gradle/version.properties"
        ]).readLines().findResult { String line ->
            line.startsWith('modVersion=') ? line.substring('modVersion='.length()).trim() : null
        }
        if (oldVersion != releaseTag) {
            throw new IllegalStateException(
                    "Moved release tag old commit version ${oldVersion} differs from ${releaseTag}")
        }
        [
                sourceCommit: newCommit,
                historicalCommit: oldCommit,
                baseTag: null,
                paths: [],
                targetIds: CatalogTools.unplannedReleaseTargets(catalog, releaseTag).collect { it.id.toString() },
                reasons: [:]
        ]
    }

    static Map selectTag(File repository, Map catalog, String releaseTag) {
        String sourceCommit = git(repository, ['rev-parse', "${releaseTag}^{commit}"]).trim()
        String baseTag = nearestPreviousTag(repository, releaseTag)
        List<String> paths = baseTag == null
                ? [] : git(repository, ['diff', '--name-only', '--no-renames', baseTag, releaseTag])
                    .readLines().findAll { !it.isBlank() }
        List<Map> historicalCatalogs = baseTag == null
                ? [] : [catalogAtRef(repository, baseTag)]
        Map affected = selectFromPaths(
                repository, catalog, paths, baseTag != null, historicalCatalogs, releaseTag)
        [sourceCommit: sourceCommit, baseTag: baseTag, paths: paths,
         targetIds: affected.targetIds, reasons: affected.reasons]
    }

    static Map selectFromPaths(
            File repository,
            Map catalog,
            Collection<String> rawPaths,
            boolean hasBaseTag,
            Collection<Map> historicalCatalogs = [],
            String version = null) {
        List<String> productionPaths = rawPaths.findAll {
            it != 'gradle/version.properties'
        } as List<String>
        Map result = CatalogTools.affectedResult(
                repository, catalog, productionPaths, historicalCatalogs)
        List<String> allTargets = CatalogTools.unplannedReleaseTargets(catalog, version).collect { it.id.toString() }
        if (version == CatalogTools.CPM_PATCH_RELEASE || !hasBaseTag || (result.targetIds as List).isEmpty()) {
            return [targetIds: allTargets, reasons: result.reasons]
        }
        List<String> selected = (result.targetIds as List).findAll { it in allTargets }
        if (selected.isEmpty()) {
            throw new IllegalStateException(
                    'Release diff affects only non-release-eligible targets')
        }
        [targetIds: selected, reasons: result.reasons]
    }

    static Map catalogAtRef(File repository, String ref) {
        Object parsed = new JsonSlurper().parseText(
                git(repository, ['show', "${ref}:gradle/targets.json"]))
        if (!(parsed instanceof Map)) {
            throw new IllegalStateException("target catalog at ${ref} is not an object")
        }
        CatalogTools.materialize(parsed) as Map
    }

    static String nearestPreviousTag(File repository, String releaseTag) {
        List<String> commits = git(repository, ['rev-list', '--first-parent', "${releaseTag}^{commit}"])
                .readLines().findAll { !it.isBlank() }
        for (String commit : commits.drop(1)) {
            List<String> tags = git(repository, ['tag', '--points-at', commit])
                    .readLines()
                    .findAll { String tag ->
                        tag != releaseTag && CatalogTools.VERSION_PATTERN.matcher(tag).matches()
                    }
                    .sort()
            if (!tags.isEmpty()) return tags.last()
        }
        null
    }

    static String git(File repository, List<String> arguments) {
        List<String> command = (['git'] + arguments).collect { it.toString() }
        Process process = new ProcessBuilder(command)
                .directory(repository)
                .start()
        String output = process.inputStream.getText('UTF-8')
        String error = process.errorStream.getText('UTF-8')
        if (process.waitFor() != 0) {
            throw new IllegalStateException("git ${arguments.join(' ')} failed: ${error.trim()}")
        }
        output
    }

    private ReleaseSelection() {}
}
