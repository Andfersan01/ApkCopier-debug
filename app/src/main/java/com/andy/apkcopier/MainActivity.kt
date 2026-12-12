package com.andy.apkcopier

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import com.android.tools.smali.baksmali.Adaptors.ClassDefinition
import com.android.tools.smali.baksmali.BaksmaliOptions
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter
import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.StringWriter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class AppItem(
    val nome: String,
    val pacote: String,
    val sourceDir: String,
    val splitDirs: Array<String>?,
    val isSystem: Boolean
)

data class MetodoEncontrado(
    val classeNome: String,
    val metodoNome: String,
    val motivoMatch: String,
    val classDef: ClassDef,
    val method: Method
)

class MainActivity : AppCompatActivity() {

    private var todosApps: List<AppItem> = emptyList()
    private var appsFiltrados: List<AppItem> = emptyList()
    private lateinit var adapter: ArrayAdapter<String>
    private lateinit var statusText: TextView
    private var appSelecionadoParaSalvar: AppItem? = null

    private val salvarArquivoLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { uri: Uri? ->
        val app = appSelecionadoParaSalvar ?: return@registerForActivityResult
        if (uri != null) copiarApkParaUri(app, uri)
    }

    private val abrirApkExternoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) processarApkExterno(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 32)
        }

        val titulo = TextView(this).apply {
            text = "APK Copier & Extrator de Código"
            textSize = 21f
            setPadding(0, 0, 0, 8)
        }

        statusText = TextView(this).apply {
            text = "Carregando aplicativos..."
            textSize = 13f
            setPadding(0, 0, 0, 12)
        }

        val btnApkExterno = Button(this).apply {
            text = "Abrir .APK do armazenamento (Extrair Funções)"
            setOnClickListener {
                abrirApkExternoLauncher.launch(arrayOf("application/vnd.android.package-archive", "*/*"))
            }
        }

        val campoBusca = EditText(this).apply {
            hint = "Buscar app instalado..."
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
            statusText.text = "Apps: ${appsFiltrados.size} (Toque em um app para buscar funções ou copiar APK)"
            adapter.clear()
            adapter.addAll(appsFiltrados.map { "${it.nome}\n${it.pacote}" })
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
            "Buscar função / mecânica e copiar código real",
            if (temSplits) "Copiar arquivo APK completo (.apks)" else "Copiar arquivo .apk",
            "Auditoria rápida de segurança"
        )

        AlertDialog.Builder(this)
            .setTitle(app.nome)
            .setItems(opcoes) { _, which ->
                when (which) {
                    0 -> abrirBuscadorDeFuncoes(app.nome, app.sourceDir)
                    1 -> {
                        appSelecionadoParaSalvar = app
                        val ext = if (temSplits) ".apks" else ".apk"
                        salvarArquivoLauncher.launch("${app.pacote}$ext")
                    }
                    2 -> rodarAuditoriaSeguranca(app.nome, app.pacote, app.sourceDir)
                }
            }
            .show()
    }

    private fun processarApkExterno(uri: Uri) {
        Toast.makeText(this, "Lendo APK...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val tempFile = File(cacheDir, "temp_inspect.apk")
                contentResolver.openInputStream(uri)?.use { input ->
                    tempFile.outputStream().use { output -> input.copyTo(output) }
                }
                withContext(Dispatchers.Main) {
                    abrirBuscadorDeFuncoes("APK Externo", tempFile.absolutePath)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Erro: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // Expande frases naturais em palavras-chave técnicas de código Android
    private fun expandirTermosBusca(consulta: String): List<String> {
        val limpa = consulta.lowercase().trim()
        val termos = mutableSetOf(limpa)

        val dicionarioSemantico = mapOf(
            listOf("anima", "animacao", "animações", "movimento", "sprite", "transicao") to
                listOf("animation", "animator", "objectanimator", "valueanimator", "lottie", "transition", "interpolate", "keyframe", "sprite", "tween"),
            listOf("comecar", "começar", "iniciar", "jogar", "start", "play") to
                listOf("start", "play", "begin", "launch", "init", "startgame", "playgame", "onplay", "jogar", "comecar"),
            listOf("clique", "botao", "botão", "onclick", "toque", "touch") to
                listOf("onclick", "ontouch", "setonclicklistener", "performclick", "tap", "button"),
            listOf("login", "entrar", "conta", "senha", "autenticar") to
                listOf("login", "signin", "auth", "authenticate", "password", "token", "oauth"),
            listOf("som", "audio", "áudio", "musica", "música", "efeito") to
                listOf("mediaplayer", "soundpool", "audiotrack", "audio", "sound", "music", "sfx"),
            listOf("salvar", "carregar", "progresso", "save", "load") to
                listOf("save", "load", "sharedpreferences", "sqlite", "write", "read", "storage"),
            listOf("fase", "nivel", "nível", "mapa", "cena") to
                listOf("level", "stage", "scene", "map", "world", "loadlevel")
        )

        for ((gatilhos, equivalentes) in dicionarioSemantico) {
            if (gatilhos.any { limpa.contains(it) }) {
                termos.addAll(equivalentes)
            }
        }

        // Também quebra palavras individuais maiores que 3 letras
        limpa.split(" ", "_", "-", "(", ")").filter { it.length > 3 }.forEach { termos.add(it) }
        return termos.toList()
    }

    private fun abrirBuscadorDeFuncoes(nomeApp: String, caminhoApk: String) {
        val layoutDialog = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }

        val inputBusca = EditText(this).apply {
            hint = "Ex: começar jogo, animações, onClick, login..."
        }

        val sugestoes = TextView(this).apply {
            text = "Dica: Você pode digitar o nome da função (start, onClick) ou o que ela faz (como animações funcionam)."
            textSize = 12f
            setPadding(0, 12, 0, 0)
        }

        layoutDialog.addView(inputBusca)
        layoutDialog.addView(sugestoes)

        AlertDialog.Builder(this)
            .setTitle("Extrair código em $nomeApp")
            .setView(layoutDialog)
            .setPositiveButton("Buscar") { _, _ ->
                val consulta = inputBusca.text.toString().trim()
                if (consulta.isNotEmpty()) {
                    executarBuscaInteligente(nomeApp, caminhoApk, consulta)
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun executarBuscaInteligente(nomeApp: String, caminhoApk: String, consultaOriginal: String) {
        val palavrasChave = expandirTermosBusca(consultaOriginal)
        Toast.makeText(this, "Buscando por: ${palavrasChave.take(4).joinToString(", ")}...", Toast.LENGTH_SHORT).show()

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val encontrados = mutableListOf<MetodoEncontrado>()
                val container = DexFileFactory.loadDexContainer(File(caminhoApk), Opcodes.getDefault())

                for (entryName in container.dexEntryNames) {
                    val dexFile = container.getEntry(entryName)?.dexFile ?: continue
                    for (classDef in dexFile.classes) {
                        val nomeClasse = classDef.type.removePrefix("L").removeSuffix(";").replace('/', '.')
                        if (nomeClasse.startsWith("android.") ||
                            nomeClasse.startsWith("androidx.") ||
                            nomeClasse.startsWith("kotlin.") ||
                            nomeClasse.startsWith("kotlinx.") ||
                            nomeClasse.startsWith("com.google.android.gms.")
                        ) {
                            continue
                        }

                        for (method in classDef.methods) {
                            if (method.name.startsWith("<")) continue
                            var matchMotivo = ""

                            val nomeMetodoLower = method.name.lowercase()
                            val nomeClasseLower = nomeClasse.lowercase()

                            // 1. Verifica nome do método ou da classe
                            val termoDireto = palavrasChave.firstOrNull {
                                nomeMetodoLower.contains(it) || nomeClasseLower.substringAfterLast('.').contains(it)
                            }
                            if (termoDireto != null) {
                                matchMotivo = "Função/Classe: '$termoDireto'"
                            }

                            // 2. Verifica strings ou chamadas de API internas da função
                            if (matchMotivo.isEmpty()) {
                                val impl = method.implementation
                                if (impl != null) {
                                    for (inst in impl.instructions) {
                                        if (inst is ReferenceInstruction) {
                                            when (val ref = inst.reference) {
                                                is StringReference -> {
                                                    val s = ref.string
                                                    if (palavrasChave.any { s.lowercase().contains(it) }) {
                                                        matchMotivo = "Texto: \"${s.take(30)}\""
                                                        break
                                                    }
                                                }
                                                is MethodReference -> {
                                                    val chamada = "${ref.definingClass}->${ref.name}".lowercase()
                                                    val termoApi = palavrasChave.firstOrNull { chamada.contains(it) }
                                                    if (termoApi != null) {
                                                        matchMotivo = "Usa API: ${ref.definingClass.substringAfterLast('/').removeSuffix(";")}.${ref.name}()"
                                                        break
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (matchMotivo.isNotEmpty()) {
                                encontrados.add(
                                    MetodoEncontrado(
                                        classeNome = nomeClasse,
                                        metodoNome = method.name,
                                        motivoMatch = matchMotivo,
                                        classDef = classDef,
                                        method = method
                                    )
                                )
                            }
                            if (encontrados.size >= 120) break
                        }
                        if (encontrados.size >= 120) break
                    }
                    if (encontrados.size >= 120) break
                }

                withContext(Dispatchers.Main) {
                    if (encontrados.isEmpty()) {
                        Toast.makeText(
                            this@MainActivity,
                            "Nenhuma função Java/Kotlin encontrada para '$consultaOriginal'. (Se for jogo Unity/Godot, a lógica fica nos arquivos .so)",
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        mostrarListaMetodosEncontrados(encontrados)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Erro na busca: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun mostrarListaMetodosEncontrados(lista: List<MetodoEncontrado>) {
        val itens = lista.map {
            "${it.metodoNome}()  [${it.motivoMatch}]\nClasse: ${it.classeNome.substringAfterLast('.')}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Funções encontradas (${lista.size})")
            .setItems(itens) { _, index ->
                exibirCodigoDaFuncao(lista[index])
            }
            .setNegativeButton("Fechar", null)
            .show()
    }

    // Gera tanto o resumo legível (fluxo lógico) quanto o código Smali completo da função
    private fun exibirCodigoDaFuncao(item: MetodoEncontrado) {
        Toast.makeText(this, "Extraindo código...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                // 1. Extrai fluxo lógico (chamadas, campos alterados e textos usados na função)
                val resumoLogico = buildString {
                    appendLine("// === RESUMO DO QUE ESTA FUNÇÃO FAZ ===")
                    val impl = item.method.implementation
                    if (impl == null) {
                        appendLine("// Método abstrato ou nativo (sem corpo DEX)")
                    } else {
                        for (inst in impl.instructions) {
                            if (inst is ReferenceInstruction) {
                                when (val ref = inst.reference) {
                                    is MethodReference -> {
                                        val cls = ref.definingClass.substringAfterLast('/').removeSuffix(";")
                                        appendLine("chama -> $cls.${ref.name}()")
                                    }
                                    is FieldReference -> {
                                        val cls = ref.definingClass.substringAfterLast('/').removeSuffix(";")
                                        appendLine("acessa variável -> $cls.${ref.name}")
                                    }
                                    is StringReference -> {
                                        appendLine("usa texto -> \"${ref.string}\"")
                                    }
                                }
                            }
                        }
                    }
                }

                // 2. Descompila o código Smali real via baksmali
                val stringWriter = StringWriter()
                val options = BaksmaliOptions()
                val classDefinition = ClassDefinition(options, item.classDef)
                val writer = BaksmaliWriter(stringWriter)
                classDefinition.writeTo(writer)
                writer.flush()

                val codigoCompletoClasse = stringWriter.toString()
                val blocos = codigoCompletoClasse.split(".method ")
                val blocoMetodo = blocos.firstOrNull {
                    it.contains(" ${item.metodoNome}(")
                }?.let { ".method $it" } ?: codigoCompletoClasse

                val saidaFinal = buildString {
                    appendLine("// Classe completa: ${item.classeNome}")
                    appendLine("// Método: ${item.metodoNome}()")
                    appendLine("// Encontrado por: ${item.motivoMatch}\n")
                    appendLine(resumoLogico)
                    appendLine("\n// === CÓDIGO REAL (BYTECODE SMALI) ===")
                    appendLine(blocoMetodo)
                }

                withContext(Dispatchers.Main) {
                    val scroll = ScrollView(this@MainActivity)
                    val tv = TextView(this@MainActivity).apply {
                        text = saidaFinal
                        textSize = 12f
                        setPadding(32, 32, 32, 32)
                        setTextIsSelectable(true)
                    }
                    scroll.addView(tv)

                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Código: ${item.metodoNome}()")
                        .setView(scroll)
                        .setPositiveButton("Copiar Tudo") { _, _ ->
                            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("CodigoFuncao", saidaFinal))
                            Toast.makeText(this@MainActivity, "Código real copiado!", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("Fechar", null)
                        .show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Erro: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun rodarAuditoriaSeguranca(nomeApp: String, pacoteApp: String, caminhoApk: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val pkgInfo = packageManager.getPackageArchiveInfo(caminhoApk, PackageManager.GET_PERMISSIONS)
                val permissoes = pkgInfo?.requestedPermissions?.toList() ?: emptyList()
                val alertas = mutableSetOf<String>()

                val mapaSuspeitos = mapOf(
                    "Ldalvik/system/DexClassLoader;" to "Carregamento dinâmico oculto (DexClassLoader)",
                    "Landroid/telephony/SmsManager;" to "Envio/leitura de SMS",
                    "Ljava/lang/Runtime;->exec" to "Execução de comandos Shell",
                    "Landroid/accessibilityservice/AccessibilityService;" to "Serviço de Acessibilidade (leitura de tela)"
                )

                val container = DexFileFactory.loadDexContainer(File(caminhoApk), Opcodes.getDefault())
                for (entryName in container.dexEntryNames) {
                    val dexFile = container.getEntry(entryName)?.dexFile ?: continue
                    for (classDef in dexFile.classes) {
                        for (method in classDef.methods) {
                            val impl = method.implementation ?: continue
                            for (inst in impl.instructions) {
                                if (inst is ReferenceInstruction && inst.reference is MethodReference) {
                                    val sig = "${(inst.reference as MethodReference).definingClass}->${(inst.reference as MethodReference).name}"
                                    mapaSuspeitos.forEach { (k, v) -> if (sig.contains(k)) alertas.add(v) }
                                }
                            }
                        }
                    }
                }

                val texto = buildString {
                    appendLine("Pacote: $pacoteApp\n")
                    appendLine("=== ALERTAS (${alertas.size}) ===")
                    if (alertas.isEmpty()) appendLine("Nenhum comportamento suspeito detectado.")
                    else alertas.forEach { appendLine("⚠️ $it") }
                    appendLine("\n=== PERMISSÕES (${permissoes.size}) ===")
                    permissoes.forEach { appendLine("• ${it.substringAfterLast('.')}") }
                }

                withContext(Dispatchers.Main) {
                    val scroll = ScrollView(this@MainActivity)
                    val tv = TextView(this@MainActivity).apply {
                        text = texto
                        setPadding(32, 32, 32, 32)
                        setTextIsSelectable(true)
                    }
                    scroll.addView(tv)
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Segurança: $nomeApp")
                        .setView(scroll)
                        .setPositiveButton("Fechar", null)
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
