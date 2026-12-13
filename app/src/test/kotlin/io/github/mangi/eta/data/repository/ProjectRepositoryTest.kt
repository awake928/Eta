package io.github.mangi.eta.data.repository

import io.github.mangi.eta.agent.terminal.TerminalExecutionContext
import io.github.mangi.eta.agent.terminal.TerminalRuntime
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.ProjectWorkingDirKind
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProjectRepositoryTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private val context = RuntimeEnvironment.getApplication()
    private lateinit var workspace: File

    @Before
    fun setUp() {
        EtaDatabase.closeForTests()
        context.deleteDatabase("eta.db")
        TerminalRuntime.initialize(context)
        workspace = File(TerminalExecutionContext.capture(context).linuxHostWorkspacePath)
    }

    @Test
    fun createsNestedDirectoryBeforeSavingAndAcceptsAnExistingDirectory() = runBlocking {
        val project = ProjectRepository.create(
            context, "示例", workingDirKind = ProjectWorkingDirKind.WORKSPACE,
            workingDirPath = "demo/nested", createDirIfMissing = true,
        )
        assertTrue(workspace.resolve("demo/nested").isDirectory)
        assertEquals(project, ProjectRepository.get(context, project.id))
        val updated = ProjectRepository.update(context, project.copy(name = "新名称"), createDirIfMissing = true)
        assertEquals(updated, ProjectRepository.get(context, project.id))
    }

    @Test
    fun aRegularFileIsNotADirectoryAndFailedCreateDoesNotPersist() {
        workspace.resolve("not-a-directory").writeText("file")
        assertThrows(IOException::class.java) {
            runBlocking {
                ProjectRepository.create(
                    context, "示例", workingDirKind = ProjectWorkingDirKind.WORKSPACE,
                    workingDirPath = "not-a-directory", createDirIfMissing = true,
                )
            }
        }
        assertTrue(runBlocking { ProjectRepository.list(context) }.isEmpty())
    }

    @Test
    fun failedDirectoryCreationLeavesPreviousProjectUntouched() {
        val original = runBlocking { ProjectRepository.create(context, "原名称") }
        workspace.resolve("not-a-directory").writeText("file")
        assertThrows(IOException::class.java) {
            runBlocking {
                ProjectRepository.update(
                    context,
                    original.copy(
                        name = "新名称", workingDirKind = ProjectWorkingDirKind.WORKSPACE,
                        workingDirPath = "not-a-directory/nested",
                    ),
                    createDirIfMissing = true,
                )
            }
        }
        assertEquals(original, runBlocking { ProjectRepository.get(context, original.id) })
    }

    @Test
    fun appDirectoryCreationRejectsExistingLinksOutsideWorkspace() {
        val outside = temporaryFolder.newFolder("outside")
        Files.createSymbolicLink(workspace.resolve("link").toPath(), outside.toPath())
        assertThrows(IOException::class.java) {
            runBlocking {
                ProjectRepository.create(
                    context, "示例", workingDirKind = ProjectWorkingDirKind.WORKSPACE,
                    workingDirPath = "link", createDirIfMissing = true,
                )
            }
        }
        assertTrue(runBlocking { ProjectRepository.list(context) }.isEmpty())
    }

    @Test
    fun linuxProjectsUseTheSamePhysicalWorkspaceAndCannotCreateThroughOutsideLinks() {
        val original = runBlocking {
            ProjectRepository.create(
                context, "Linux", workingDirKind = ProjectWorkingDirKind.LINUX,
                workingDirPath = "/workspace/demo/./nested", createDirIfMissing = true,
            )
        }
        assertTrue(workspace.resolve("demo/nested").isDirectory)
        assertEquals("/workspace/demo/nested", original.workingDirPath)
        val outside = temporaryFolder.newFolder("outside")
        Files.createSymbolicLink(workspace.resolve("demo/link").toPath(), outside.toPath())
        assertThrows(IOException::class.java) {
            runBlocking {
                ProjectRepository.update(
                    context, original.copy(workingDirPath = "/workspace/demo/link/new/child"),
                    createDirIfMissing = true,
                )
            }
        }
        assertFalse(outside.resolve("new").exists())
        assertEquals(original, runBlocking { ProjectRepository.get(context, original.id) })
    }

    @Test
    fun linuxDirectoryCreationRejectsTraversalAndUnknownMountsBeforeSaving() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                ProjectRepository.create(
                    context, "Linux", workingDirKind = ProjectWorkingDirKind.LINUX,
                    workingDirPath = "/workspace/../other", createDirIfMissing = true,
                )
            }
        }
        assertThrows(IOException::class.java) {
            runBlocking {
                ProjectRepository.create(
                    context, "Linux", workingDirKind = ProjectWorkingDirKind.LINUX,
                    workingDirPath = "/workspace/mounts/not-configured/new", createDirIfMissing = true,
                )
            }
        }
        assertFalse(workspace.resolve("mounts/not-configured").exists())
        assertTrue(runBlocking { ProjectRepository.list(context) }.isEmpty())
    }

    @Test
    fun rootDirectoryCommandChecksActualDirectoryRatherThanFileOrOutsideLink() {
        // 只在 JVM 临时目录中以当前身份验证命令，不调用 su。
        val root = temporaryFolder.newFolder("workspace")
        val outside = temporaryFolder.newFolder("outside")
        Files.createSymbolicLink(root.resolve("link").toPath(), outside.toPath())
        root.resolve("file").writeText("file")

        assertEquals(0, runMkdirCommand(root, "quoted ' folder", "nested"))
        assertTrue(root.resolve("quoted ' folder/nested").isDirectory)
        assertEquals(0, runMkdirCommand(root, "quoted ' folder", "nested"))
        assertNotEquals(0, runMkdirCommand(root, "file"))
        assertNotEquals(0, runMkdirCommand(root, "link", "nested"))
        assertFalse(outside.resolve("nested").exists())
    }

    private fun runMkdirCommand(root: File, vararg segments: String): Int {
        val command = ProjectRepository.rootWorkspaceMkdirCommand(root, segments.toList())
        val process = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
        assertTrue(process.waitFor(5, TimeUnit.SECONDS))
        return process.exitValue()
    }
}
