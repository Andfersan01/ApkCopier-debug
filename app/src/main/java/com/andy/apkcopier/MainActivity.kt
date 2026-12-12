package com.andy.apkcopier

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class AppItem(
    val nome: String,
    val pacote: String,
    val sourceDir: String,
    val splitDirs: Array<String>?,
    val isSystem: Boolean
)

class MainActivity : AppCompatActivity() {

    private var todosApps: List<AppItem> = emptyList()
    private var appsFiltrados: List<AppItem> = emptyList()
    private lateinit var adapter: ArrayAdapter<String>
    private lateinit var statusText: TextView
    private var appSelecionadoParaSalvar: AppItem? = null
    private var relatorioParaExportar: String = ""

    private val salvarArquivoLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { uri: Uri? ->
        val app = appSelecionadoParaSalvar ?: return@registerForActivityResult
        if (uri != null) copiarApkParaUri(app, uri)
    }

    private val salvarRelatorioLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        if (uri != null && relatorioParaExportar.isNotEmpty()) {
            lifecycleScope.launch(Dispatchers.IO) {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(relatorioParaExportar.toByteArray())
                }
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Mapa de funções salvo!", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private val abrirApkExternoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) mapearApkExterno(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 32)
        }

        val titulo = TextView(this).apply {
            text = "Extrator de APK e Funções"
            textSize = 22f
            setPadding(0, 0, 0, 8)
        }

        statusText = TextView(this).apply {
            text = "Carregando aplicativos instalados..."
            textSize = 14f
            setPadding(0, 0, 0, 16)
        }

        val btnApkExterno = Button(this).apply {
            text = "Analisar arquivo .APK do armazenamento"
            setOnClickListener {
                abrirApkExternoLauncher.launch(arrayOf("application/vnd.android.package-archive", "*/*"))
            }
        }

        val campoBusca = EditText(this).apply {
            hint = "Buscar app instalado por nome ou pacote..."
        }

        val checkSistema = CheckBox(this).apply {
            text = "Mostrar apps do sistema"
            isChecked = false
        }

        val listView = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }

        layout.addView(titulo)
        layout.addView(statusText)
        layout.addView(btnApkExterno)
        layout.addView(campoBusca)
        layout.addView(checkSistema)
        layout.addView(listView)
        setContentView(layout)

        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_2, android.R.id.text1, mutableListOf())
        listView.adapter = adapter

        fun atualizarLista() {
            val termo = campoBusca.text.toString().lowercase()
            val incluirSistema = checkSistema.isChecked
            appsFiltrados = todosApps.filter { app ->
                (incluirSistema || !app.isSystem) &&
                (app.nome.lowercase().contains(termo) || app.pacote.lowercase().contains(termo))
            }
            statusText.text = "Apps encontrados: ${appsFiltrados.size} (Toque em um app para copiar o APK)"
            adapter.clear()
            adapter.addAll(appsFiltrados.map {
                val tipo = if (!it.splitDirs.isNullOrEmpty()) " [Split APKs]" else " [APK Único]"
                "${it.nome}$tipo\n${it.pacote}"
            })
            adapter.notifyDataSetChanged()
        }

        campoBusca.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = atualizarLista()
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })

        checkSistema.setOnCheckedChangeListener { _, _ -> atualizarLista() }

        listView.setOnItemClickListener { _, _, position, _ ->
            mostrarOpcoesApp(appsFiltrados[position])
        }

        lifecycleScope.launch(Dispatchers.IO) {
            val pm = packageManager
            val instalados = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            todosApps = instalados.mapNotNull { info ->
                val src = info.sourceDir ?: return@mapNotNull null
                AppItem(
                    nome = pm.getApplicationLabel(info).toString(),
                    pacote = info.packageName,
                    sourceDir = src,
                    splitDirs = info.splitSourceDirs,
                    isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                )
            }.sortedBy { it.nome.lowercase() }

            withContext(Dispatchers.Main) { atualizarLista() }
        }
    }

    private fun mostrarOpcoesApp(app: AppItem) {
        val temSplits = !app.splitDirs.isNullOrEmpty()
        val opcoes = arrayOf(
            if (temSplits) "Copiar APK completo (.apks)" else "Copiar arquivo .apk",
            "Extrair funções e permissões (dexlib2)"
        )

        AlertDialog.Builder(this)
            .setTitle(app.nome)
            .setItems(opcoes) { _, which ->
                when (which) {
                    0 -> {
                        appSelecionadoParaSalvar = app
                        val ext = if (temSplits) ".apks" else ".apk"
                        salvarArquivoLauncher.launch("${app.pacote}$ext")
                    }
                    1 -> mapearFuncoesArquivo(app.nome, app.pacote, app.sourceDir)
                }
            }
            .show()
    }

    private fun mapearApkExterno(uri: Uri) {
        Toast.makeText(this, "Lendo APK externo...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val tempFile = File(cacheDir, "temp_audit.apk")
                contentResolver.openInputStream(uri)?.use { input ->
                    tempFile.outputStream().use { output -> input.copyTo(output) }
                }
                val pkgInfo = packageManager.getPackageArchiveInfo(tempFile.absolutePath, 0)
                val pacote = pkgInfo?.packageName ?: "apk.externo"
                withContext(Dispatchers.Main) {
                    mapearFuncoesArquivo("APK Externo", pacote, tempFile.absolutePath)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Erro ao abrir APK: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun mapearFuncoesArquivo(nomeApp: String, pacoteApp: String, caminhoApk: String) {
        Toast.makeText(this, "Mapeando funções...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val pkgInfo = packageManager.getPackageArchiveInfo(
                    caminhoApk, PackageManager.GET_PERMISSIONS
                )
                val permissoes = pkgInfo?.requestedPermissions?.toList() ?: emptyList()

                val recursosDetectados = mutableSetOf<String>()
                val alertasSeguranca = mutableSetOf<String>()
                val funcoesProprias = mutableSetOf<String>()

                val prefixoPacote = "L" + pacoteApp.replace('.', '/')

                val mapaCategorias = mapOf(
                    "Landroid/hardware/camera" to "Câmera / Captura de Foto e Vídeo",
                    "Landroid/media/AudioRecord" to "Gravação de Microfone",
                    "Landroid/media/MediaPlayer" to "Reprodução de Áudio/Vídeo",
                    "Landroid/location/LocationManager" to "Geolocalização / GPS",
                    "Landroid/bluetooth/" to "Conexão Bluetooth",
                    "Landroid/net/wifi/" to "Gerenciamento de Wi-Fi",
                    "Landroid/database/sqlite/" to "Banco de Dados Local (SQLite)",
                    "Lokhttp3/" to "Requisições de Internet (OkHttp)",
                    "Lretrofit2/" to "Consumo de API REST (Retrofit)",
                    "Landroid/webkit/WebView" to "Navegador Embutido (WebView)",
                    "Landroid/app/NotificationManager" to "Notificações Push/Locais"
                )

                val mapaSuspeitos = mapOf(
                    "Ldalvik/system/DexClassLoader;" to "Carregamento dinâmico de código oculto (DexClassLoader)",
                    "Landroid/telephony/SmsManager;" to "Envio/leitura de SMS",
                    "Ljava/lang/Runtime;->exec" to "Execução de comandos Shell no sistema",
                    "Landroid/accessibilityservice/AccessibilityService;" to "Serviço de Acessibilidade (pode ler tela/toques)",
                    "Landroid/media/projection/MediaProjection;" to "Gravação/Captura de tela"
                )

                val container = DexFileFactory.loadDexContainer(File(caminhoApk), Opcodes.getDefault())
                for (entryName in container.dexEntryNames) {
                    val dexFile = container.getEntry(entryName)?.dexFile ?: continue
                    for (classDef in dexFile.classes) {
                        val ehClasseDoApp = classDef.type.startsWith(prefixoPacote)

                        for (method in classDef.methods) {
                            if (ehClasseDoApp && !method.name.startsWith("<") && method.name.length > 2) {
                                val nomeLimpoClass = classDef.type.substringAfterLast('/').removeSuffix(";")
                                funcoesProprias.add("$nomeLimpoClass -> ${method.name}()")
                            }

                            val impl = method.implementation ?: continue
                            for (inst in impl.instructions) {
                                if (inst is ReferenceInstruction && inst.reference is MethodReference) {
                                    val ref = inst.reference as MethodReference
                                    val assinatura = "${ref.definingClass}->${ref.name}"

                                    mapaCategorias.forEach { (chave, descricao) ->
                                        if (assinatura.contains(chave)) recursosDetectados.add(descricao)
                                    }
                                    mapaSuspeitos.forEach { (chave, alerta) ->
                                        if (assinatura.contains(chave)) alertasSeguranca.add(alerta)
                                    }
                                }
                            }
                        }
                    }
                }

                val resultado = buildString {
                    appendLine("APP: $nomeApp ($pacoteApp)\n")

                    appendLine("=== 1. ALERTAS DE SEGURANÇA (${alertasSeguranca.size}) ===")
                    if (alertasSeguranca.isEmpty()) appendLine("Nenhum comportamento suspeito encontrado.")
                    else alertasSeguranca.forEach { appendLine("⚠️ $it") }

                    appendLine("\n=== 2. RECURSOS E MÓDULOS DETECTADOS ===")
                    if (recursosDetectados.isEmpty()) appendLine("Apenas interface básica.")
                    else recursosDetectados.forEach { appendLine("• $it") }

                    appendLine("\n=== 3. PERMISSÕES EXIGIDAS (${permissoes.size}) ===")
                    permissoes.forEach { appendLine("• ${it.substringAfterLast('.')}") }

                    appendLine("\n=== 4. FUNÇÕES INTERNAS DO APP (${funcoesProprias.size}) ===")
                    funcoesProprias.take(80).forEach { appendLine("• $it") }
                    if (funcoesProprias.size > 80) appendLine("... (+${funcoesProprias.size - 80} funções no arquivo exportado)")
                }

                relatorioParaExportar = buildString {
                    appendLine("MAPA COMPLETO DE FUNÇÕES: $nomeApp ($pacoteApp)\n")
                    appendLine("ALERTAS:\n${alertasSeguranca.joinToString("\n")}\n")
                    appendLine("RECURSOS:\n${recursosDetectados.joinToString("\n")}\n")
                    appendLine("PERMISSÕES:\n${permissoes.joinToString("\n")}\n")
                    appendLine("TODAS AS FUNÇÕES (${funcoesProprias.size}):")
                    funcoesProprias.forEach { appendLine(it) }
                }

                withContext(Dispatchers.Main) {
                    val scroll = ScrollView(this@MainActivity)
                    val tv = TextView(this@MainActivity).apply {
                        text = resultado
                        setPadding(32, 32, 32, 32)
                        setTextIsSelectable(true)
                    }
                    scroll.addView(tv)

                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Funções: $nomeApp")
                        .setView(scroll)
                        .setPositiveButton("Fechar", null)
                        .setNeutralButton("Salvar .txt") { _, _ ->
                            salvarRelatorioLauncher.launch("funcoes_$pacoteApp.txt")
                        }
                        .show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Erro: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun copiarApkParaUri(app: AppItem, destinoUri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                contentResolver.openOutputStream(destinoUri)?.use { out ->
                    val splits = app.splitDirs
                    if (splits.isNullOrEmpty()) {
                        FileInputStream(File(app.sourceDir)).use { it.copyTo(out) }
                    } else {
                        ZipOutputStream(out).use { zip ->
                            (listOf(app.sourceDir) + splits).forEach { caminho ->
                                val f = File(caminho)
                                zip.putNextEntry(ZipEntry(f.name))
                                FileInputStream(f).use { it.copyTo(zip) }
                                zip.closeEntry()
                            }
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "APK copiado com sucesso!", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Erro: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
