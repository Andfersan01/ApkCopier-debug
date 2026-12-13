package com.andy.apkcopier

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.android.apksig.ApkSigner
import com.android.tools.smali.baksmali.Adaptors.ClassDefinition
import com.android.tools.smali.baksmali.BaksmaliOptions
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter
import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.base.reference.BaseStringReference
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.MethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction21c
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction10x
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction11n
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction11x
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction21c
import com.android.tools.smali.dexlib2.rewriter.ClassDefRewriter
import com.android.tools.smali.dexlib2.rewriter.DexRewriter
import com.android.tools.smali.dexlib2.rewriter.InstructionRewriter
import com.android.tools.smali.dexlib2.rewriter.MethodRewriter
import com.android.tools.smali.dexlib2.rewriter.Rewriter
import com.android.tools.smali.dexlib2.rewriter.RewriterModule
import com.android.tools.smali.dexlib2.rewriter.Rewriters
import com.android.tools.smali.smali.Smali
import com.android.tools.smali.smali.SmaliOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.StringWriter
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.cert.X509Certificate
import java.util.Date
import java.util.zip.CRC32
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

data class FuncaoSuspeita(
    val classeTipo: String,
    val metodoNome: String,
    val retornoTipo: String,
    val motivo: String
)

class MainActivity : AppCompatActivity() {

    private var todosApps: List<AppItem> = emptyList()
    private var appsFiltrados: List<AppItem> = emptyList()
    private var appAtivo: AppItem? = null

    private lateinit var statusHeader: TextView
    private lateinit var txtAppSelecionado: TextView
    private lateinit var listaAppsView: ListView
    private lateinit var containerWorkspace: ScrollView
    private lateinit var workspaceContent: LinearLayout

    private lateinit var tabAppsBtn: TextView
    private lateinit var tabCodigoBtn: TextView
    private lateinit var tabEscudoBtn: TextView

    private val classesSmaliEditadas = mutableMapOf<String, String>()
    private val metodosNeutralizados = mutableSetOf<String>()
    private val textosSubstituidos = mutableMapOf<String, String>()
    private var novoIconeBytes: ByteArray? = null
    private var ultimoApkGerado: File? = null

    private val abrirApkExternoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) carregarApkExterno(uri)
    }

    private val escolherIconeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            novoIconeBytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            Toast.makeText(this, "Novo ícone carregado!", Toast.LENGTH_SHORT).show()
            renderizarAbaCodigo()
        }
    }

    private val salvarApkLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")
    ) { uri: Uri? ->
        val apk = ultimoApkGerado ?: return@registerForActivityResult
        if (uri != null && apk.exists()) {
            lifecycleScope.launch(Dispatchers.IO) {
                contentResolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(apk).use { it.copyTo(out) }
                }
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "APK salvo no armazenamento!", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        construirInterfaceStudio()
    }

    private fun criarCard(corFundo: String, corBorda: String = "#2A3241", raio: Float = 24f): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(corFundo))
            cornerRadius = raio
            setStroke(2, Color.parseColor(corBorda))
        }
    }

    private fun construirInterfaceStudio() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0E14"))
            setPadding(28, 42, 28, 24)
        }

        val headerBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = criarCard("#131822", "#1F2937", 28f)
            setPadding(32, 28, 32, 28)
        }

        val titulo = TextView(this).apply {
            text = "⚡ DEX FORGE STUDIO v2.2"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
        }

        statusHeader = TextView(this).apply {
            text = "Indexando pacotes do sistema..."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            setPadding(0, 6, 0, 12)
        }

        txtAppSelecionado = TextView(this).apply {
            text = "Alvo ativo: Nenhum (selecione um app abaixo)"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
        }

        headerBox.addView(titulo)
        headerBox.addView(statusHeader)
        headerBox.addView(txtAppSelecionado)
        root.addView(headerBox)

        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 20, 0, 20)
        }

        fun criarBotaoAba(texto: String): TextView {
            return TextView(this).apply {
                text = texto
                gravity = Gravity.CENTER
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setPadding(16, 22, 16, 22)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(6, 0, 6, 0)
                }
            }
        }

        tabAppsBtn = criarBotaoAba("1. APPS")
        tabCodigoBtn = criarBotaoAba("2. CÓDIGO & RECRIAR")
        tabEscudoBtn = criarBotaoAba("3. ESCUDO LIMPAR")

        tabBar.addView(tabAppsBtn)
        tabBar.addView(tabCodigoBtn)
        tabBar.addView(tabEscudoBtn)
        root.addView(tabBar)

        val painelApps = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        val btnAbrirExterno = Button(this).apply {
            text = "+ CARREGAR .APK EXTERNO"
            setTextColor(Color.parseColor("#0B0E14"))
            background = criarCard("#38BDF8", "#38BDF8", 20f)
            setTypeface(null, Typeface.BOLD)
            setOnClickListener {
                abrirApkExternoLauncher.launch(arrayOf("application/vnd.android.package-archive", "*/*"))
            }
        }

        val campoBusca = EditText(this).apply {
            hint = "Filtrar app por nome ou pacote..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            background = criarCard("#131822", "#334155", 18f)
            setPadding(28, 22, 28, 22)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, 16, 0, 12)
            }
        }

        val checkSistema = CheckBox(this).apply {
            text = "Incluir apps do sistema"
            setTextColor(Color.parseColor("#94A3B8"))
            isChecked = false
        }

        listaAppsView = ListView(this).apply {
            dividerHeight = 12
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        painelApps.addView(btnAbrirExterno)
        painelApps.addView(campoBusca)
        painelApps.addView(checkSistema)
        painelApps.addView(listaAppsView)

        containerWorkspace = ScrollView(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        workspaceContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        containerWorkspace.addView(workspaceContent)

        root.addView(painelApps)
        root.addView(containerWorkspace)
        setContentView(root)

        fun selecionarAba(indice: Int) {
            val abas = listOf(tabAppsBtn, tabCodigoBtn, tabEscudoBtn)
            abas.forEachIndexed { idx, tv ->
                if (idx == indice) {
                    tv.background = criarCard("#1E293B", "#38BDF8", 18f)
                    tv.setTextColor(Color.parseColor("#38BDF8"))
                } else {
                    tv.background = criarCard("#131822", "#1E293B", 18f)
                    tv.setTextColor(Color.parseColor("#94A3B8"))
                }
            }
            if (indice == 0) {
                painelApps.visibility = View.VISIBLE
                containerWorkspace.visibility = View.GONE
            } else {
                painelApps.visibility = View.GONE
                containerWorkspace.visibility = View.VISIBLE
                if (indice == 1) renderizarAbaCodigo() else renderizarAbaEscudo()
            }
        }

        tabAppsBtn.setOnClickListener { selecionarAba(0) }
        tabCodigoBtn.setOnClickListener { selecionarAba(1) }
        tabEscudoBtn.setOnClickListener { selecionarAba(2) }

        fun filtrarLista() {
            val q = campoBusca.text.toString().lowercase()
            val sis = checkSistema.isChecked
            appsFiltrados = todosApps.filter {
                (sis || !it.isSystem) && (it.nome.lowercase().contains(q) || it.pacote.lowercase().contains(q))
            }
            statusHeader.text = "${appsFiltrados.size} pacotes prontos para engenharia reversa"
            listaAppsView.adapter = object : BaseAdapter() {
                override fun getCount() = appsFiltrados.size
                override fun getItem(p: Int) = appsFiltrados[p]
                override fun getItemId(p: Int) = p.toLong()
                override fun getView(pos: Int, convertView: View?, parent: ViewGroup?): View {
                    val item = appsFiltrados[pos]
                    val card = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        background = criarCard("#131822", "#1E293B", 20f)
                        setPadding(28, 24, 28, 24)
                    }
                    val t1 = TextView(this@MainActivity).apply {
                        text = item.nome
                        setTextColor(Color.WHITE)
                        textSize = 15f
                        setTypeface(null, Typeface.BOLD)
                    }
                    val t2 = TextView(this@MainActivity).apply {
                        text = item.pacote
                        setTextColor(Color.parseColor("#38BDF8"))
                        textSize = 12f
                    }
                    card.addView(t1)
                    card.addView(t2)
                    return card
                }
            }
        }

        campoBusca.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = filtrarLista()
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
        checkSistema.setOnCheckedChangeListener { _, _ -> filtrarLista() }

        listaAppsView.setOnItemClickListener { _, _, pos, _ ->
            definirAppAlvo(appsFiltrados[pos])
            selecionarAba(1)
        }

        selecionarAba(0)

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
            withContext(Dispatchers.Main) { filtrarLista() }
        }
    }

    private fun definirAppAlvo(app: AppItem) {
        appAtivo = app
        classesSmaliEditadas.clear()
        metodosNeutralizados.clear()
        textosSubstituidos.clear()
        novoIconeBytes = null
        ultimoApkGerado = null
        txtAppSelecionado.text = "Alvo ativo: ${app.nome} (${app.pacote})"
    }

    private fun carregarApkExterno(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            val temp = File(cacheDir, "externo_alvo.apk")
            contentResolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { out -> input.copyTo(out) }
            }
            val pkg = packageManager.getPackageArchiveInfo(temp.absolutePath, 0)
            val app = AppItem(
                nome = pkg?.packageName?.substringAfterLast('.') ?: "APK Externo",
                pacote = pkg?.packageName ?: "com.externo.apk",
                sourceDir = temp.absolutePath,
                splitDirs = null,
                isSystem = false
            )
            withContext(Dispatchers.Main) {
                definirAppAlvo(app)
                tabCodigoBtn.performClick()
            }
        }
    }

    private fun renderizarAbaCodigo() {
        workspaceContent.removeAllViews()
        val app = appAtivo
        if (app == null) {
            workspaceContent.addView(TextView(this).apply {
                text = "Selecione um aplicativo na aba 1. APPS primeiro."
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(24, 48, 24, 24)
            })
            return
        }

        val cardEditor = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = criarCard("#131822", "#1E293B", 24f)
            setPadding(28, 28, 28, 28)
        }

        cardEditor.addView(TextView(this).apply {
            text = "📂 ABRIR & EDITAR CÓDIGO DO APP"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
        })

        val inputBuscaClasse = EditText(this).apply {
            hint = "Buscar classe ou função (ex: MainActivity, coins, o.an3)..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            background = criarCard("#0B0E14", "#334155", 16f)
            setPadding(24, 20, 24, 20)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, 16, 0, 12)
            }
        }

        val btnBuscarAbrirCodigo = Button(this).apply {
            text = "ABRIR CLASSES DO APP (EDITAR CÓDIGO)"
            setTextColor(Color.WHITE)
            background = criarCard("#2563EB", "#3B82F6", 16f)
            setOnClickListener {
                listarClassesParaEditar(app, inputBuscaClasse.text.toString().trim())
            }
        }

        cardEditor.addView(inputBuscaClasse)
        cardEditor.addView(btnBuscarAbrirCodigo)
        workspaceContent.addView(cardEditor)

        val cardCustom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = criarCard("#131822", "#1E293B", 24f)
            setPadding(28, 28, 28, 28)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, 20, 0, 20)
            }
        }

        cardCustom.addView(TextView(this).apply {
            text = "🎨 RECRIAR DO SEU JEITO (TEXTOS & ÍCONE)"
            setTextColor(Color.parseColor("#A855F7"))
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
        })

        val inputDe = EditText(this).apply {
            hint = "Texto original no app (ex: Comprar VIP)"
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
        }
        val inputPara = EditText(this).apply {
            hint = "Substituir por (ex: Modo Liberado)"
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
        }
        val btnAddTexto = Button(this).apply {
            text = "+ Adicionar Substituição de Texto"
            setTextColor(Color.WHITE)
            background = criarCard("#1E293B", "#475569", 14f)
            setOnClickListener {
                val de = inputDe.text.toString()
                val para = inputPara.text.toString()
                if (de.isNotEmpty()) {
                    textosSubstituidos[de] = para
                    inputDe.setText("")
                    inputPara.setText("")
                    Toast.makeText(this@MainActivity, "Regra adicionada: '$de' -> '$para'", Toast.LENGTH_SHORT).show()
                    renderizarAbaCodigo()
                }
            }
        }

        val btnTrocarIcone = Button(this).apply {
            text = if (novoIconeBytes != null) "✔ Novo Ícone PNG Selecionado" else "Escolher Novo Ícone (.png)"
            setTextColor(Color.WHITE)
            background = criarCard("#1E293B", "#475569", 14f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, 12, 0, 0)
            }
            setOnClickListener {
                escolherIconeLauncher.launch(arrayOf("image/png", "image/*"))
            }
        }

        cardCustom.addView(inputDe)
        cardCustom.addView(inputPara)
        cardCustom.addView(btnAddTexto)
        cardCustom.addView(btnTrocarIcone)
        workspaceContent.addView(cardCustom)

        val cardBuild = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = criarCard("#131822", "#10B981", 24f)
            setPadding(28, 28, 28, 28)
        }

        cardBuild.addView(TextView(this).apply {
            text = "🚀 RECRIAR & INSTALAR APLICATIVO"
            setTextColor(Color.parseColor("#10B981"))
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
        })

        val avisoSplits = if (!app.splitDirs.isNullOrEmpty()) {
            "\n🧩 Fusão streaming ativa: ${app.splitDirs.size} Split APKs serão mesclados."
        } else ""

        cardBuild.addView(TextView(this).apply {
            text = "• Classes com código editado: ${classesSmaliEditadas.size}\n" +
                   "• Funções suspeitas neutralizadas: ${metodosNeutralizados.size}\n" +
                   "• Textos substituídos: ${textosSubstituidos.size}\n" +
                   "• Ícone modificado: ${if (novoIconeBytes != null) "Sim" else "Não"}$avisoSplits"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13f
            setPadding(0, 12, 0, 18)
        })

        val btnCompilar = Button(this).apply {
            text = "RECRIAR E ASSINAR NOVO APK"
            setTextColor(Color.parseColor("#0B0E14"))
            background = criarCard("#10B981", "#10B981", 18f)
            setTypeface(null, Typeface.BOLD)
            setOnClickListener { compilarApkRecriado(app) }
        }
        cardBuild.addView(btnCompilar)

        if (ultimoApkGerado != null && ultimoApkGerado!!.exists()) {
            val btnInstalar = Button(this).apply {
                text = "📲 INSTALAR APP AGORA (DIRETO DO APP)"
                setTextColor(Color.WHITE)
                background = criarCard("#059669", "#34D399", 18f)
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(0, 14, 0, 0)
                }
                setOnClickListener { instalarApkDiretamente(ultimoApkGerado!!) }
            }

            val btnSalvar = Button(this).apply {
                text = "💾 SALVAR CÓPIA DO .APK"
                setTextColor(Color.WHITE)
                background = criarCard("#1E293B", "#475569", 18f)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(0, 10, 0, 0)
                }
                setOnClickListener { salvarApkLauncher.launch("${app.pacote}_recriado.apk") }
            }

            cardBuild.addView(btnInstalar)
            cardBuild.addView(btnSalvar)
        }

        workspaceContent.addView(cardBuild)
    }

    private fun listarClassesParaEditar(app: AppItem, filtro: String) {
        Toast.makeText(this, "Abrindo classes do DEX...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val classes = mutableListOf<ClassDef>()
                val prefixoBase = app.pacote.split(".").take(2).joinToString(".")
                val filtroLow = filtro.lowercase()
                val container = DexFileFactory.loadDexContainer(File(app.sourceDir), Opcodes.getDefault())

                for (entryName in container.dexEntryNames) {
                    val dex = container.getEntry(entryName)?.dexFile ?: continue
                    for (c in dex.classes) {
                        val nome = c.type.removePrefix("L").removeSuffix(";").replace('/', '.')
                        if (filtroLow.isEmpty()) {
                            if (prefixoBase.isNotEmpty() && !nome.startsWith(prefixoBase)) continue
                            classes.add(c)
                        } else {
                            val bateClasse = nome.lowercase().contains(filtroLow)
                            val bateMetodo = c.methods.any { it.name.lowercase().contains(filtroLow) }
                            if (bateClasse || bateMetodo) classes.add(c)
                        }
                        if (classes.size >= 120) break
                    }
                    if (classes.size >= 120) break
                }

                withContext(Dispatchers.Main) {
                    if (classes.isEmpty()) {
                        Toast.makeText(this@MainActivity, "Nenhuma classe encontrada.", Toast.LENGTH_SHORT).show()
                    } else {
                        val nomes = classes.map {
                            val n = it.type.removePrefix("L").removeSuffix(";").replace('/', '.')
                            "$n (${it.methods.count()} métodos)"
                        }.toTypedArray()
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("Selecione uma Classe para Abrir o Código")
                            .setItems(nomes) { _, idx -> abrirEditorCodigoClasse(classes[idx]) }
                            .show()
                    }
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { mostrarErroDetalhado("Erro ao ler DEX", t) }
            }
        }
    }

    private fun abrirEditorCodigoClasse(classDef: ClassDef) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val smaliAtual = classesSmaliEditadas[classDef.type] ?: run {
                    val sw = StringWriter()
                    ClassDefinition(BaksmaliOptions(), classDef).writeTo(BaksmaliWriter(sw))
                    sw.flush()
                    sw.toString()
                }

                withContext(Dispatchers.Main) {
                    val editor = EditText(this@MainActivity).apply {
                        setText(smaliAtual)
                        textSize = 11f
                        typeface = Typeface.MONOSPACE
                        setTextColor(Color.parseColor("#E2E8F0"))
                        setBackgroundColor(Color.parseColor("#0B0E14"))
                        setPadding(24, 24, 24, 24)
                    }

                    val scroll = ScrollView(this@MainActivity).apply { addView(editor) }

                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Editor: ${classDef.type.substringAfterLast('/').removeSuffix(";")}")
                        .setView(scroll)
                        .setPositiveButton("Salvar Modificação no Código") { _, _ ->
                            classesSmaliEditadas[classDef.type] = editor.text.toString()
                            Toast.makeText(this@MainActivity, "Código salvo para recompilação!", Toast.LENGTH_SHORT).show()
                            renderizarAbaCodigo()
                        }
                        .setNegativeButton("Cancelar", null)
                        .show()
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { mostrarErroDetalhado("Erro ao abrir classe", t) }
            }
        }
    }

    private fun renderizarAbaEscudo() {
        workspaceContent.removeAllViews()
        val app = appAtivo
        if (app == null) {
            workspaceContent.addView(TextView(this).apply {
                text = "Selecione um aplicativo na aba 1. APPS primeiro."
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(24, 48, 24, 24)
            })
            return
        }

        val cardEscudo = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = criarCard("#131822", "#F59E0B", 24f)
            setPadding(28, 28, 28, 28)
        }

        cardEscudo.addView(TextView(this).apply {
            text = "🛡️ ESCUDO DE LIMPEZA SEGURA"
            setTextColor(Color.parseColor("#F59E0B"))
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
        })

        cardEscudo.addView(TextView(this).apply {
            text = "Varre o código em busca de funções suspeitas (SMS oculto, comandos shell, carregamento dinâmico oculto, leitura de tela) e neutraliza o interior delas retornando valores seguros para o app continuar funcionando sem travar."
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13f
            setPadding(0, 12, 0, 20)
        })

        val btnEscanear = Button(this).apply {
            text = "ESCANEAR FUNÇÕES SUSPEITAS AGORA"
            setTextColor(Color.parseColor("#0B0E14"))
            background = criarCard("#F59E0B", "#F59E0B", 18f)
            setTypeface(null, Typeface.BOLD)
            setOnClickListener { escanearENeutralizarSuspeitas(app) }
        }

        cardEscudo.addView(btnEscanear)
        workspaceContent.addView(cardEscudo)
    }

    private fun escanearENeutralizarSuspeitas(app: AppItem) {
        Toast.makeText(this, "Analisando chamadas suspeitas no bytecode...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val suspeitas = mutableListOf<FuncaoSuspeita>()
                val regras = mapOf(
                    "Landroid/telephony/SmsManager;" to "Envio/Interceptação de SMS",
                    "Ljava/lang/Runtime;->exec" to "Execução de comando Shell oculto",
                    "Ldalvik/system/DexClassLoader;" to "Carregamento dinâmico de código externo",
                    "Landroid/accessibilityservice/AccessibilityService;" to "Leitura/Controle de tela via Acessibilidade"
                )

                val container = DexFileFactory.loadDexContainer(File(app.sourceDir), Opcodes.getDefault())
                for (entryName in container.dexEntryNames) {
                    val dex = container.getEntry(entryName)?.dexFile ?: continue
                    for (c in dex.classes) {
                        for (m in c.methods) {
                            val impl = m.implementation ?: continue
                            for (inst in impl.instructions) {
                                if (inst is ReferenceInstruction && inst.reference is MethodReference) {
                                    val ref = inst.reference as MethodReference
                                    val sig = "${ref.definingClass}->${ref.name}"
                                    val motivo = regras.entries.firstOrNull { sig.contains(it.key) }?.value
                                    if (motivo != null) {
                                        suspeitas.add(FuncaoSuspeita(c.type, m.name, m.returnType, motivo))
                                        break
                                    }
                                }
                            }
                        }
                    }
                }

                withContext(Dispatchers.Main) {
                    if (suspeitas.isEmpty()) {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("App Limpo!")
                            .setMessage("Nenhuma função suspeita crítica foi detectada no bytecode deste aplicativo.")
                            .setPositiveButton("OK", null)
                            .show()
                    } else {
                        val listaTexto = suspeitas.joinToString("\n\n") {
                            "⚠️ ${it.motivo}\nLocal: ${it.classeTipo.substringAfterLast('/').removeSuffix(";")}.${it.metodoNome}()"
                        }
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("${suspeitas.size} Funções Suspeitas Encontradas")
                            .setMessage("Deseja neutralizar todas essas funções de forma segura (mantendo a estrutura do app intacta para não fechar sozinho)?\n\n$listaTexto")
                            .setPositiveButton("Neutralizar Todas e Recriar") { _, _ ->
                                suspeitas.forEach { metodosNeutralizados.add("${it.classeTipo}->${it.metodoNome}") }
                                tabCodigoBtn.performClick()
                                Toast.makeText(this@MainActivity, "${suspeitas.size} funções marcadas para neutralização segura!", Toast.LENGTH_LONG).show()
                            }
                            .setNegativeButton("Cancelar", null)
                            .show()
                    }
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { mostrarErroDetalhado("Erro ao escanear", t) }
            }
        }
    }

    private fun criarCorpoSeguroParaRetorno(returnType: String, registerCount: Int): MethodImplementation {
        val regs = maxOf(registerCount, 1)
        return when (returnType) {
            "V" -> ImmutableMethodImplementation(
                regs,
                listOf(ImmutableInstruction10x(Opcode.RETURN_VOID)),
                null,
                null
            )
            "Z", "B", "S", "C", "I" -> ImmutableMethodImplementation(
                regs,
                listOf(
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
                    ImmutableInstruction11x(Opcode.RETURN, 0)
                ),
                null,
                null
            )
            else -> ImmutableMethodImplementation(
                regs,
                listOf(
                    ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
                    ImmutableInstruction11x(Opcode.RETURN_OBJECT, 0)
                ),
                null,
                null
            )
        }
    }

    // Grava entradas ZipEntry.STORED (como .so de 150MB+ e resources.arsc) em blocos de 64KB
    // sem carregar o ficheiro inteiro na RAM (evita OutOfMemoryError)
    private fun escreverEntradaStoredEmStreaming(
        inputProvider: () -> InputStream,
        nomeEntrada: String,
        zipOut: ZipOutputStream
    ) {
        val crc = CRC32()
        var tamanhoTotal = 0L
        val buffer = ByteArray(65536)

        // Passagem 1: calcula CRC32 e tamanho exato lendo em blocos de 64KB
        inputProvider().use { input ->
            while (true) {
                val lidos = input.read(buffer)
                if (lidos <= 0) break
                crc.update(buffer, 0, lidos)
                tamanhoTotal += lidos
            }
        }

        val entry = ZipEntry(nomeEntrada).apply {
            method = ZipEntry.STORED
            size = tamanhoTotal
            compressedSize = tamanhoTotal
            this.crc = crc.value
        }

        zipOut.putNextEntry(entry)
        // Passagem 2: copia os bytes em streaming direto para o APK final
        inputProvider().use { input ->
            while (true) {
                val lidos = input.read(buffer)
                if (lidos <= 0) break
                zipOut.write(buffer, 0, lidos)
            }
        }
        zipOut.closeEntry()
    }

    private fun compilarApkRecriado(app: AppItem) {
        Toast.makeText(this, "Recompilando e assinando APK...", Toast.LENGTH_LONG).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                cacheDir.listFiles()?.filter { it.name.startsWith("forge_") }?.forEach { it.deleteRecursively() }

                val workDir = File(cacheDir, "forge_${System.currentTimeMillis()}").apply { mkdirs() }
                val unsignedApk = File(workDir, "unsigned.apk")
                val signedApk = File(workDir, "${app.pacote}_forged.apk")

                val precisaAlterarDex = classesSmaliEditadas.isNotEmpty() ||
                    metodosNeutralizados.isNotEmpty() ||
                    textosSubstituidos.isNotEmpty()

                val dexModificados = mutableMapOf<String, File>()

                if (precisaAlterarDex) {
                    val classesCompiladasManualmente = mutableMapOf<String, ClassDef>()
                    if (classesSmaliEditadas.isNotEmpty()) {
                        val smaliDir = File(workDir, "smali_src").apply { mkdirs() }
                        classesSmaliEditadas.values.forEachIndexed { idx, code ->
                            File(smaliDir, "Edited_$idx.smali").writeText(code)
                        }
                        val patchedDexFile = File(workDir, "patched_manual.dex")
                        val options = SmaliOptions().apply { outputDexFile = patchedDexFile.absolutePath }
                        Smali.assemble(options, smaliDir.absolutePath)
                        val loadedPatched = DexFileFactory.loadDexFile(patchedDexFile, Opcodes.getDefault())
                        loadedPatched.classes.forEach { classesCompiladasManualmente[it.type] = it }
                    }

                    val container = DexFileFactory.loadDexContainer(File(app.sourceDir), Opcodes.getDefault())

                    val rewriter = DexRewriter(object : RewriterModule() {
                        override fun getClassDefRewriter(rewriters: Rewriters): Rewriter<ClassDef> {
                            return object : ClassDefRewriter(rewriters) {
                                override fun rewrite(classDef: ClassDef): ClassDef {
                                    return classesCompiladasManualmente[classDef.type]
                                        ?: super.rewrite(classDef)
                                }
                            }
                        }

                        override fun getMethodRewriter(rewriters: Rewriters): Rewriter<Method> {
                            return object : MethodRewriter(rewriters) {
                                override fun rewrite(method: Method): Method {
                                    val chave = "${method.definingClass}->${method.name}"
                                    if (metodosNeutralizados.contains(chave) && method.implementation != null) {
                                        val base = super.rewrite(method)
                                        return object : Method by base {
                                            override fun getImplementation(): MethodImplementation {
                                                return criarCorpoSeguroParaRetorno(
                                                    method.returnType,
                                                    method.implementation?.registerCount ?: 1
                                                )
                                            }
                                        }
                                    }
                                    return super.rewrite(method)
                                }
                            }
                        }

                        override fun getInstructionRewriter(rewriters: Rewriters): Rewriter<Instruction> {
                            return object : InstructionRewriter(rewriters) {
                                override fun rewrite(inst: Instruction): Instruction {
                                    if (inst is Instruction21c && inst.reference is StringReference && textosSubstituidos.isNotEmpty()) {
                                        val orig = (inst.reference as StringReference).string
                                        var valor = orig
                                        textosSubstituidos.forEach { (de, para) ->
                                            if (valor.contains(de)) valor = valor.replace(de, para)
                                        }
                                        if (valor != orig) {
                                            val novaRef = object : BaseStringReference() {
                                                override fun getString(): String = valor
                                            }
                                            return ImmutableInstruction21c(inst.opcode, inst.registerA, novaRef)
                                        }
                                    }
                                    return super.rewrite(inst)
                                }
                            }
                        }
                    })

                    for (entryName in container.dexEntryNames) {
                        val dexOrig = container.getEntry(entryName)?.dexFile ?: continue
                        val temAlvoNesteDex = dexOrig.classes.any { c ->
                            classesCompiladasManualmente.containsKey(c.type) ||
                            metodosNeutralizados.any { it.startsWith("${c.type}->") } ||
                            textosSubstituidos.isNotEmpty()
                        }
                        if (temAlvoNesteDex) {
                            val dexNovo = rewriter.dexFileRewriter.rewrite(dexOrig)
                            val outDex = File(workDir, entryName)
                            DexFileFactory.writeDexFile(outDex.absolutePath, dexNovo)
                            dexModificados[entryName] = outDex
                        }
                    }
                }

                val entradasAdicionadas = mutableSetOf<String>()
                val copyBuffer = ByteArray(65536)

                ZipOutputStream(FileOutputStream(unsignedApk)).use { zipOut ->
                    // 1. Grava primeiro o APK principal (base.apk) em streaming
                    ZipFile(File(app.sourceDir)).use { zipIn ->
                        val entries = zipIn.entries()
                        while (entries.hasMoreElements()) {
                            val entry = entries.nextElement()
                            val nome = entry.name
                            if (nome.startsWith("META-INF/") &&
                                (nome.endsWith(".SF") || nome.endsWith(".RSA") || nome.endsWith(".DSA") || nome == "META-INF/MANIFEST.MF")
                            ) continue
                            if (!entradasAdicionadas.add(nome)) continue

                            when {
                                dexModificados.containsKey(nome) -> {
                                    val f = dexModificados[nome]!!
                                    zipOut.putNextEntry(ZipEntry(nome))
                                    FileInputStream(f).use { it.copyTo(zipOut, copyBuffer.size) }
                                    zipOut.closeEntry()
                                }
                                novoIconeBytes != null && nome.contains("ic_launcher") && nome.endsWith(".png") -> {
                                    zipOut.putNextEntry(ZipEntry(nome))
                                    zipOut.write(novoIconeBytes!!)
                                    zipOut.closeEntry()
                                }
                                nome == "resources.arsc" || nome.endsWith(".so") -> {
                                    escreverEntradaStoredEmStreaming(
                                        { zipIn.getInputStream(entry) },
                                        nome,
                                        zipOut
                                    )
                                }
                                else -> {
                                    zipOut.putNextEntry(ZipEntry(nome))
                                    zipIn.getInputStream(entry).use { input ->
                                        while (true) {
                                            val r = input.read(copyBuffer)
                                            if (r <= 0) break
                                            zipOut.write(copyBuffer, 0, r)
                                        }
                                    }
                                    zipOut.closeEntry()
                                }
                            }
                        }
                    }

                    // 2. Mescla bibliotecas e assets dos Split APKs em streaming (zero uso extra de RAM)
                    app.splitDirs?.forEach { splitPath ->
                        val splitFile = File(splitPath)
                        if (splitFile.exists()) {
                            ZipFile(splitFile).use { zipSplit ->
                                val entries = zipSplit.entries()
                                while (entries.hasMoreElements()) {
                                    val entry = entries.nextElement()
                                    val nome = entry.name
                                    if (nome == "AndroidManifest.xml" || nome == "resources.arsc" || nome.startsWith("META-INF/")) continue
                                    if (!entradasAdicionadas.add(nome)) continue

                                    if (nome.endsWith(".so")) {
                                        escreverEntradaStoredEmStreaming(
                                            { zipSplit.getInputStream(entry) },
                                            nome,
                                            zipOut
                                        )
                                    } else {
                                        zipOut.putNextEntry(ZipEntry(nome))
                                        zipSplit.getInputStream(entry).use { input ->
                                            while (true) {
                                                val r = input.read(copyBuffer)
                                                if (r <= 0) break
                                                zipOut.write(copyBuffer, 0, r)
                                            }
                                        }
                                        zipOut.closeEntry()
                                    }
                                }
                            }
                        }
                    }
                }

                assinarApkComChaveEmbutida(unsignedApk, signedApk)
                unsignedApk.delete()

                withContext(Dispatchers.Main) {
                    ultimoApkGerado = signedApk
                    renderizarAbaCodigo()
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("APK Recriado e Assinado!")
                        .setMessage("O aplicativo foi reconstruído com sucesso.\n\nDeseja instalar agora?\n(Nota: Desinstale o app original antes caso o Android informe conflito de assinatura.)")
                        .setPositiveButton("Instalar Agora") { _, _ -> instalarApkDiretamente(signedApk) }
                        .setNegativeButton("Depois", null)
                        .show()
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) {
                    mostrarErroDetalhado("Falha ao Recriar APK", t)
                }
            }
        }
    }

    private fun mostrarErroDetalhado(titulo: String, t: Throwable) {
        val detalhes = "${t::class.java.simpleName}: ${t.message}\n\n${t.stackTraceToString().take(800)}"
        val tv = TextView(this).apply {
            text = detalhes
            textSize = 11f
            setPadding(32, 24, 32, 24)
            setTextIsSelectable(true)
        }
        AlertDialog.Builder(this)
            .setTitle(titulo)
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("Copiar Erro") { _, _ ->
                val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cb.setPrimaryClip(ClipData.newPlainText("CrashLog", detalhes))
            }
            .setNegativeButton("Fechar", null)
            .show()
    }

    private fun instalarApkDiretamente(apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, "Autorize 'Instalar apps desconhecidos' para este app e tente novamente.", Toast.LENGTH_LONG).show()
            val intentPerm = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intentPerm)
            return
        }

        val apkUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", apkFile)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(installIntent)
    }

    private fun assinarApkComChaveEmbutida(apkEntrada: File, apkSaida: File) {
        val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val keyPair = kpg.generateKeyPair()

        val x500Class = Class.forName("org.bouncycastle.asn1.x500.X500Name")
        val issuer = x500Class.getConstructor(String::class.java).newInstance("CN=DexForge, O=Android, C=BR")
        val builderClass = Class.forName("org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder")
        val builder = builderClass.getConstructor(
            x500Class,
            BigInteger::class.java,
            Date::class.java,
            Date::class.java,
            x500Class,
            PublicKey::class.java
        ).newInstance(
            issuer,
            BigInteger.valueOf(System.currentTimeMillis()),
            Date(System.currentTimeMillis() - 86400000L),
            Date(System.currentTimeMillis() + 86400000L * 3650),
            issuer,
            keyPair.public
        )

        val signerBuilderClass = Class.forName("org.bouncycastle.operator.jcajce.JcaContentSignerBuilder")
        val signerBuilder = signerBuilderClass.getConstructor(String::class.java).newInstance("SHA256WithRSA")
        val contentSigner = signerBuilderClass.getMethod("build", PrivateKey::class.java)
            .invoke(signerBuilder, keyPair.private)

        val holder = builderClass.getMethod("build", Class.forName("org.bouncycastle.operator.ContentSigner"))
            .invoke(builder, contentSigner)

        val convClass = Class.forName("org.bouncycastle.cert.jcajce.JcaX509CertificateConverter")
        val conv = convClass.getConstructor().newInstance()
        val cert = convClass.getMethod("getCertificate", holder.javaClass)
            .invoke(conv, holder) as X509Certificate

        val signerConfig = ApkSigner.SignerConfig.Builder("DexForgeKey", keyPair.private, listOf(cert)).build()
        ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(apkEntrada)
            .setOutputApk(apkSaida)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()
            .sign()
    }
}
