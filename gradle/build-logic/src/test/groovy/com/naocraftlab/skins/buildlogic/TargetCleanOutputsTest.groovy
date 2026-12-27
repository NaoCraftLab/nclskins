package com.naocraftlab.skins.buildlogic

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import java.nio.file.Files
import java.nio.file.Path

import static org.junit.jupiter.api.Assertions.assertEquals

class TargetCleanOutputsTest {
    @TempDir Path root

    @Test
    void discoversOnlyBuildOutputsOfIndependentTargets() {
        Path fabric = target('targets/26.2/fabric', 'settings.gradle')
        Path forge = target('targets/1.20.1/forge', 'settings.gradle.kts')
        Files.createDirectories(root.resolve('targets/26.2/notes/build'))
        target('targets/26.2/fabric/runs/fake', 'settings.gradle')
        Path other = target('.worktrees/other/targets/26.2/fabric', 'settings.gradle')
        if (root.fileSystem.supportedFileAttributeViews().contains('posix')) {
            Files.createSymbolicLink(root.resolve('targets/26.2/linked'), other.parent)
            Path linkedOutput = target('targets/26.2/linked-output', 'settings.gradle')
            Files.delete(linkedOutput)
            Files.createSymbolicLink(linkedOutput, other)
        }
        assertEquals([fabric.toFile(), forge.toFile()] as Set, TargetCleanOutputs.find(root) as Set)
    }

    private Path target(String relative, String settings) {
        Path dir = root.resolve(relative)
        Files.createDirectories(dir.resolve('build'))
        Files.createFile(dir.resolve(settings))
        return dir.resolve('build')
    }
}
