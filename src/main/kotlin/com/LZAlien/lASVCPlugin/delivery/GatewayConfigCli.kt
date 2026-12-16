package com.LZAlien.lASVCPlugin.delivery

import com.LZAlien.lASVCPlugin.BuildConstants
import com.LZAlien.lASVCPlugin.gateway.runtime.GatewayConfigurationFailure
import com.LZAlien.lASVCPlugin.gateway.runtime.GatewaySettings
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import kotlin.system.exitProcess

/** Offline deployment commands; deliberately do not load Velocity or any gateway provider. */
object GatewayConfigCli {
    private const val TEMPLATE = "/gateway.properties.example"
    private val usage = """
        LASVCPlugin ${BuildConstants.VERSION}
        用法：java -jar <stock-all.jar> init <新 gateway.properties 路径>
              java -jar <stock-all.jar> preflight <gateway.properties 路径>
    """.trimIndent()

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size == 1 && args[0] == "--help") {
            println(usage)
            return
        }
        if (args.size != 2 || args[0] !in setOf("init", "preflight")) {
            System.err.println(usage)
            exitProcess(2)
        }
        try {
            val file = Path.of(args[1]).toAbsolutePath()
            when (args[0]) {
                "init" -> generate(file)
                "preflight" -> preflight(file)
            }
        } catch (failure: GatewayConfigurationFailure) {
            fail(failure.message.orEmpty())
        } catch (_: FileAlreadyExistsException) {
            fail("文件已存在；不会覆盖现有网关配置。")
        } catch (_: InvalidPathException) {
            fail("配置文件路径无效。")
        } catch (_: IOException) {
            fail("无法读写配置文件；请检查路径和权限。")
        } catch (_: SecurityException) {
            fail("没有权限读取环境或访问文件；请以 Velocity 运行账户检查。")
        }
    }

    private fun generate(file: Path) {
        val template = checkNotNull(javaClass.getResourceAsStream(TEMPLATE)) { "Stock JAR is missing the config template." }
        template.use { source ->
            Files.createDirectories(file.parent)
            Files.newOutputStream(file, CREATE_NEW, WRITE).use { source.copyTo(it) }
        }
        println("已生成配置。按注释登记网关、设置两个 URL、配置进程环境变量并预建 journal；随后运行 preflight。")
    }

    private fun preflight(file: Path) {
        val settings = GatewaySettings.load(file)
        settings.startupCredential(System.getenv())
        settings.checkJournalDirectory()
        val mode = if (settings.waitingServer == null) "固定 LimboAPI" else "显式专用后端"
        println("离线预检通过；等候方式：$mode。已校验配置、凭据格式及 journal 目录。")
        println("未访问网络、启动 Velocity 或打开 journal；不验证凭据有效性、端点绑定、代理配置或后端可达性。")
    }

    private fun fail(message: String): Nothing {
        System.err.println("LASVCPlugin：$message")
        exitProcess(1)
    }
}
