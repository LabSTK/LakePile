package dev.labstk.lakepile.buildlogic.verification

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import javax.inject.Inject

/**
 * Brings `gradle/verification-metadata.xml` up to date, complete for every host.
 *
 * 1. Gradle's own writer runs for this host (`--write-verification-metadata sha256`), in a
 *    build of its own, with the tasks that resolve everything the build uses.
 * 2. For every artifact in the result that exists once per host (the Kotlin/Native toolchain
 *    above all), the same artifact for the other hosts is fetched from the same repository, its
 *    publisher's signature is checked, and its checksum is added.
 *
 * The other hosts' artifacts are read as a stream and hashed; they are not kept. Gradle only
 * ever adds entries, so runs on different machines merge.
 */
@DisableCachingByDefault(because = "It reads from the network and rewrites files of the repository")
abstract class UpdateVerificationMetadataTask
    @Inject
    constructor(
        private val execOperations: ExecOperations,
    ) : DefaultTask() {
        @get:Internal
        abstract val repositoryDirectory: DirectoryProperty

        @get:Internal
        abstract val metadataFile: RegularFileProperty

        @get:Internal
        abstract val signersFile: RegularFileProperty

        /** The tasks the writer's build runs, so that everything resolved while tasks execute is seen too. */
        @get:Input
        abstract val writerTasks: ListProperty<String>

        /** Base addresses of the Maven repositories the build resolves from, each ending in a slash. */
        @get:Input
        abstract val repositories: ListProperty<String>

        /** Addresses a public key can be fetched from, with `%s` where the 16-digit key id goes. */
        @get:Input
        abstract val keyServers: ListProperty<String>

        /** Skips step 1. For a machine where the file is current for the host and only the other hosts are missing. */
        @get:Input
        abstract val otherHostsOnly: Property<Boolean>

        @TaskAction
        fun update() {
            if (!otherHostsOnly.get()) writeForThisHost()
            OtherHostArtifacts(
                metadataFile.get().asFile,
                signersFile.get().asFile,
                repositories.get(),
                keyServers.get(),
                HttpTransport(),
                logger,
            ).add()
        }

        private fun writeForThisHost() {
            val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
            val wrapper = if (windows) listOf("cmd", "/c", "gradlew.bat") else listOf("./gradlew")
            logger.lifecycle("Step 1: Gradle's writer for this host (a build of its own: ${writerTasks.get().joinToString(" ")})")
            execOperations.exec {
                workingDir = repositoryDirectory.get().asFile
                commandLine(wrapper + listOf("--write-verification-metadata", "sha256") + writerTasks.get())
            }
        }
    }
