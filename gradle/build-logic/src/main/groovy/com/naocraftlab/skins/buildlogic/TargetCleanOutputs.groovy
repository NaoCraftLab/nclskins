package com.naocraftlab.skins.buildlogic

import java.nio.file.Files
import java.nio.file.Path

import static java.nio.file.LinkOption.NOFOLLOW_LINKS

final class TargetCleanOutputs {
    static List<File> find(Path root) {
        directories(root.resolve('targets')).collectMany { Path version ->
            directories(version).findAll { Path loader ->
                Files.isRegularFile(loader.resolve('settings.gradle'), NOFOLLOW_LINKS) ||
                        Files.isRegularFile(loader.resolve('settings.gradle.kts'), NOFOLLOW_LINKS)
            }.collect { it.resolve('build') }.findAll {
                Files.isDirectory(it, NOFOLLOW_LINKS)
            }.collect { it.toFile() }
        }
    }

    private static List<Path> directories(Path parent) {
        if (!Files.isDirectory(parent, NOFOLLOW_LINKS)) return []
        Files.newDirectoryStream(parent).withCloseable { children ->
            children.findAll { Files.isDirectory(it, NOFOLLOW_LINKS) }
        }
    }
}
