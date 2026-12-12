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
import java.util.zip.ZipFile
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
            "Buscar função / moedas e copiar código real",
            if (temSplits) "Copiar arquivo APK completo (.apks)" else "Copiar arquivo .apk",
            "Detectar motor do jogo / app (Unity, Godot, Nativo)",
            "Auditoria rápida de segurança"
        )

        AlertDialog.Builder(this)
            .setTitle(app.nome)
            .setItems(opcoes) { _, which ->
                when (which) {
                    0 -> abrirBuscadorDeFuncoes(app.nome, app.pacote, app.sourceDir)
                    1 -> {
                        appSelecionadoParaSalvar = app
                        val ext = if (temSplits) ".apks" else ".apk"
                        salvarArquivoLauncher.launch("${app.pacote}$ext")
                    }
                    2 -> inspecionarMotorApk(app.nome, app.sourceDir)
                    3 -> rodarAuditoriaSeguranca(app.nome, app.pacote, app.sourceDir)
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
                val pkgInfo = packageManager.getPackageArchiveInfo(tempFile.absolutePath, 0)
                val pacoteDetectado = pkgInfo?.packageName ?: ""
                val nomeDetectado = pkgInfo?.applicationInfo?.let {
                    it.sourceDir = tempFile.absolutePath
                    it.publicSourceDir = tempFile.absolutePath
                    packageManager.getApplicationLabel(it).toString()
                } ?: "APK Externo"

                withContext(Dispatchers.Main) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("$nomeDetectado ($pacoteDetectado)")
                        .setItems(arrayOf(
                            "Buscar função / moedas e copiar código real",
                            "Detectar motor do jogo / app (Unity, Godot, Nativo)"
                        )) { _, which ->
                            if (which == 0) abrirBuscadorDeFuncoes(nomeDetectado, pacoteDetectado, tempFile.absolutePath)
                            else inspecionarMotorApk(nomeDetectado, tempFile.absolutePath)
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

    private fun inspecionarMotorApk(nomeApp: String, caminhoApk: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val libsNativas = mutableListOf<String>()
                ZipFile(File(caminhoApk)).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.name.endsWith(".so")) {
                            libsNativas.add(entry.name.substringAfterLast('/'))
                        }
                    }
                }

                val unicas = libsNativas.distinct().sorted()
                val diagnostico = when {
                    unicas.any { it.contains("libil2cpp.so") || it.contains("libunity.so") } ->
                        "🎮 Motor detectado: UNITY (IL2CPP / C#)\n\n⚠️ Onde estão as moedas e a lógica: Compiladas em código de máquina dentro de 'libil2cpp.so'. Os arquivos .dex contêm apenas anúncios, login e compras Google Play."
                    unicas.any { it.contains("libgodot") } ->
                        "🎮 Motor detectado: GODOT ENGINE\n\n⚠️ Onde estão as moedas e a lógica: Dentro dos scripts compilados do pacote Godot (.pck) e 'libgodot_android.so'."
                    unicas.any { it.contains("libUE4.so") || it.contains("libUnreal.so") } ->
                        "🎮 Motor detectado: UNREAL ENGINE\n\n⚠️ Onde estão as moedas e a lógica: Compiladas em C++ nativo dentro da biblioteca Unreal (.so)."
                    unicas.any { it.contains("libcocos") } ->
                        "🎮 Motor detectado: COCOS2D\n\n⚠️ Onde estão as moedas e a lógica: Em C++ (.so) ou scripts Lua/JS na pasta assets/."
                    unicas.any { it.contains("libreactnative") || it.contains("libhermes") } ->
                        "📱 Tecnologia: REACT NATIVE\n\n💡 Onde está a lógica: No arquivo 'index.android.bundle' dentro da pasta assets/."
                    else ->
                        "📱 Tecnologia: ANDROID NATIVO (Java / Kotlin)\n\n✅ Onde estão as moedas e a lógica: Diretamente nos arquivos .dex! Você pode usar a busca de funções normalmente."
                }

                val textoCompleto = buildString {
                    appendLine(diagnostico)
                    appendLine("\n=== BIBLIOTAS NATIVAS ENCONTRADAS (${unicas.size}) ===")
                    if (unicas.isEmpty()) appendLine("Nenhuma biblioteca .so encontrada.")
                    else unicas.forEach { appendLine("• $it") }
                }

                withContext(Dispatchers.Main) {
                    val scroll = ScrollView(this@MainActivity)
                    val tv = TextView(this@MainActivity).apply {
                        text = textoCompleto
                        setPadding(32, 32, 32, 32)
                        setTextIsSelectable(true)
                    }
                    scroll.addView(tv)
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Motor: $nomeApp")
                        .setView(scroll)
                        .setPositiveButton("Fechar", null)
                        .show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Erro ao ler APK: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun expandirTermosBusca(consulta: String): List<String> {
        val limpa = consulta.lowercase().trim()
        val termos = mutableSetOf(limpa)

        val dicionarioSemantico = mapOf(
            listOf("moeda", "moedas", "coin", "coins", "ouro", "gold", "saldo", "dinheiro") to
                listOf("coin", "coins", "gold", "gem", "gems", "diamond", "wallet", "balance", "saldo", "moeda", "addcoins", "setcoins", "credit"),
            listOf("anima", "animacao", "animações", "movimento", "sprite", "transicao") to
                listOf("animation", "animator", "objectanimator", "valueanimator", "lottie", "transition", "interpolate", "keyframe", "sprite", "tween"),
            listOf("comecar", "começar", "iniciar", "jogar", "start", "play") to
                listOf("startgame", "playgame", "onplay", "begin", "launch", "jogar", "comecar"),
            listOf("clique", "botao", "botão", "onclick", "toque", "touch") to
                listOf("onclick", "ontouch", "setonclicklistener", "performclick", "button"),
            listOf("login", "entrar", "conta", "senha", "autenticar") to
                listOf("login", "signin", "authenticate", "password", "token", "oauth"),
            listOf("som", "audio", "áudio", "musica", "música", "efeito") to
                listOf("mediaplayer", "soundpool", "audiotrack", "audio", "sound", "music", "sfx"),
            listOf("salvar", "carregar", "progresso", "save", "load") to
                listOf("save", "load", "sharedpreferences", "sqlite", "storage"),
            listOf("fase", "nivel", "nível", "mapa", "cena") to
                listOf("level", "stage", "scene", "map", "world", "loadlevel")
        )

        for ((gatilhos, equivalentes) in dicionarioSemantico) {
            if (gatilhos.any { limpa.contains(it) }) {
                termos.addAll(equivalentes)
            }
        }

        val stopWords = setOf("como", "para", "onde", "funciona", "funcionam", "achar", "get", "set")
        limpa.split(" ", "_", "-", "(", ")")
            .filter { it.length > 3 && !stopWords.contains(it) }
            .forEach { termos.add(it) }

        return termos.toList()
    }

    private fun abrirBuscadorDeFuncoes(nomeApp: String, pacoteApp: String, caminhoApk: String) {
        val layoutDialog = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }

        val inputBusca = EditText(this).apply {
            hint = "Ex: moedas, coin, screen, pro, billing..."
        }

        val checkApenasApp = CheckBox(this).apply {
            text = if (pacoteApp.isNotEmpty()) {
                "Buscar apenas no código do próprio app ($pacoteApp)"
            } else {
                "Buscar apenas no código do próprio app (ignorar todos os SDKs externos)"
            }
            isChecked = true
            setPadding(0, 16, 0, 8)
        }

        val btnListarTodasApp = Button(this).apply {
            text = "Listar TODAS as funções do próprio app"
        }

        val sugestoes = TextView(this).apply {
            text = "Quando marcado, ignora 100% dos SDKs de anúncios e analisa só o pacote do criador do app."
            textSize = 12f
            setPadding(0, 8, 0, 0)
        }

        layoutDialog.addView(inputBusca)
        layoutDialog.addView(checkApenasApp)
        layoutDialog.addView(btnListarTodasApp)
        layoutDialog.addView(sugestoes)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Extrair código em $nomeApp")
            .setView(layoutDialog)
            .setPositiveButton("Buscar") { _, _ ->
                val consulta = inputBusca.text.toString().trim()
                if (consulta.isNotEmpty()) {
                    executarBuscaInteligente(caminhoApk, pacoteApp, consulta, checkApenasApp.isChecked)
                }
            }
            .setNegativeButton("Cancelar", null)
            .create()

        btnListarTodasApp.setOnClickListener {
            dialog.dismiss()
            executarBuscaInteligente(caminhoApk, pacoteApp, "*", true)
        }

        dialog.show()
    }

    private fun extrairPrefixoBasePacote(pacote: String): String {
        val partes = pacote.split(".")
        return if (partes.size >= 2) "${partes[0]}.${partes[1]}" else pacote
    }

    private fun ehBibliotecaExterna(nomeClasse: String): Boolean {
        val prefixosIgnorados = listOf(
            "android.",
            "androidx.",
            "kotlin.",
            "kotlinx.",
            "java.",
            "javax.",
            "dalvik.",
            "com.google.",
            "com.appsflyer.",
            "com.applovin.",
            "com.unity3d.",
            "com.facebook.",
            "com.ironsource.",
            "com.vungle.",
            "com.mbridge.",
            "com.bytedance.",
            "com.chartboost.",
            "com.inmobi.",
            "com.adjust.",
            "com.amazon.",
            "com.apm.",
            "com.fyber.",
            "com.smaato.",
            "com.pubmatic.",
            "com.criteo.",
            "com.verve.",
            "com.taboola.",
            "com.outbrain.",
            "coil.",
            "okhttp3.",
            "okio.",
            "retrofit2.",
            "org.jetbrains.",
            "org.slf4j.",
            "io.reactivex."
        )
        if (prefixosIgnorados.any { nomeClasse.startsWith(it) }) return true

        val nomeSimples = nomeClasse.substringAfterLast('.')
        if (nomeSimples.startsWith("AF") && (nomeSimples.endsWith("SDK") || nomeSimples.startsWith("AFAd") || nomeSimples.startsWith("AFLogger"))) {
            return true
        }

        return false
    }

    private fun executarBuscaInteligente(
        caminhoApk: String,
        pacoteApp: String,
        consultaOriginal: String,
        apenasCodigoProprio: Boolean
    ) {
        val listarTudoProprio = consultaOriginal == "*"
        val palavrasChave = if (listarTudoProprio) emptyList() else expandirTermosBusca(consultaOriginal)
        val prefixoBase = extrairPrefixoBasePacote(pacoteApp)

        val msgToast = if (listarTudoProprio) {
            "Listando funções próprias de $prefixoBase..."
        } else {
            "Buscando por: ${palavrasChave.take(5).joinToString(", ")}..."
        }
        Toast.makeText(this, msgToast, Toast.LENGTH_SHORT).show()

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val encontrados = mutableListOf<MetodoEncontrado>()
                val container = DexFileFactory.loadDexContainer(File(caminhoApk), Opcodes.getDefault())

                for (entryName in container.dexEntryNames) {
                    val dexFile = container.getEntry(entryName)?.dexFile ?: continue
                    for (classDef in dexFile.classes) {
                        val nomeClasse = classDef.type.removePrefix("L").removeSuffix(";").replace('/', '.')

                        if (apenasCodigoProprio && prefixoBase.isNotEmpty()) {
                            if (!nomeClasse.startsWith(prefixoBase)) continue
                        } else {
                            if (ehBibliotecaExterna(nomeClasse)) continue
                        }

                        for (method in classDef.methods) {
                            if (method.name.startsWith("<")) continue

                            if (listarTudoProprio) {
                                encontrados.add(
                                    MetodoEncontrado(
                                        classeNome = nomeClasse,
                                        metodoNome = method.name,
                                        motivoMatch = "Pacote próprio ($prefixoBase)",
                                        classDef = classDef,
                                        method = method
                                    )
                                )
                                if (encontrados.size >= 250) break
                                continue
                            }

                            var matchMotivo = ""
                            val nomeMetodoLower = method.name.lowercase()
                            val nomeClasseSimplesLower = nomeClasse.substringAfterLast('.').lowercase()

                            val termoDireto = palavrasChave.firstOrNull {
                                nomeMetodoLower.contains(it) || nomeClasseSimplesLower.contains(it)
                            }
                            if (termoDireto != null) {
                                matchMotivo = "Função/Classe: '$termoDireto'"
                            }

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
                                                is FieldReference -> {
                                                    val campo = ref.name.lowercase()
                                                    val termoCampo = palavrasChave.firstOrNull { campo.contains(it) }
                                                    if (termoCampo != null) {
                                                        matchMotivo = "Variável: ${ref.name}"
                                                        break
                                                    }
                                                }
                                                is MethodReference -> {
                                                    val chamada = "${ref.definingClass}->${ref.name}".lowercase()
                                                    val termoApi = palavrasChave.firstOrNull { chamada.contains(it) }
                                                    if (termoApi != null) {
                                                        matchMotivo = "Chama: ${ref.definingClass.substringAfterLast('/').removeSuffix(";")}.${ref.name}()"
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
                            if (encontrados.size >= 200) break
                        }
                        if (encontrados.size >= 250) break
                    }
                    if (encontrados.size >= 250) break
                }

                withContext(Dispatchers.Main) {
                    if (encontrados.isEmpty()) {
                        val dica = if (apenasCodigoProprio) {
                            "Nada encontrado no pacote '$prefixoBase' para '$consultaOriginal'. Tente usar 'Listar TODAS as funções do próprio app' ou desmarque a opção para buscar em tudo."
                        } else {
                            "Nada encontrado para '$consultaOriginal'. Use 'Detectar motor do jogo' para ver se usa Unity/Godot (.so)."
                        }
                        Toast.makeText(this@MainActivity, dica, Toast.LENGTH_LONG).show()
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
            .setTitle("Funções Encontradas (${lista.size})")
            .setItems(itens) { _, index ->
                exibirCodigoDaFuncao(lista[index])
            }
            .setNegativeButton("Fechar", null)
            .show()
    }

    private fun exibirCodigoDaFuncao(item: MetodoEncontrado) {
        Toast.makeText(this, "Extraindo código...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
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
