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
import android.util.Base64
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.android.apksig.ApkSigner
import com.android.tools.smali.baksmali.Adaptors.ClassDefinition
import com.android.tools.smali.baksmali.BaksmaliOptions
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.rewriter.DexRewriter
import com.android.tools.smali.dexlib2.rewriter.Rewriter
import com.android.tools.smali.dexlib2.rewriter.RewriterModule
import com.android.tools.smali.dexlib2.rewriter.Rewriters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.StringWriter
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Date
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.security.auth.x500.X500Principal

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
    private var arquivoGeradoParaExportar: File? = null
    private var novoIconeUriSelecionado: Uri? = null
    private var callbackIconeSelecionado: ((Uri) -> Unit)? = null

    private val salvarArquivoLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val gerado = arquivoGeradoParaExportar
        if (gerado != null && gerado.exists()) {
            exportarArquivoGeradoParaUri(gerado, uri)
            arquivoGeradoParaExportar = null
            return@registerForActivityResult
        }
        val app = appSelecionadoParaSalvar ?: return@registerForActivityResult
        copiarApkParaUri(app, uri)
    }

    private val abrirApkExternoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) processarApkExterno(uri)
    }

    private val escolherIconeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            novoIconeUriSelecionado = uri
            callbackIconeSelecionado?.invoke(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 32)
        }

        val titulo = TextView(this).apply {
            text = "APK Reverse Studio & Cloner"
            textSize = 21f
            setPadding(0, 0, 0, 8)
        }

        statusText = TextView(this).apply {
            text = "Carregando aplicativos..."
            textSize = 13f
            setPadding(0, 0, 0, 12)
        }

        val btnApkExterno = Button(this).apply {
            text = "Abrir .APK do armazenamento (Analisar / Recriar)"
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
            statusText.text = "Apps: ${appsFiltrados.size} (Toque para Engenharia Reversa ou Recriação)"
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
            mostrarMenuEngenhariaReversa(appsFiltrados[position])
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

    private fun mostrarMenuEngenhariaReversa(app: AppItem) {
        val temSplits = !app.splitDirs.isNullOrEmpty()
        val opcoes = arrayOf(
            "1. Recriar & Modificar APK (Trocar textos, ícone, DEX e assinar)",
            "2. Gerar Projeto Fonte (Engenharia Reversa -> Código Kotlin/XML)",
            "3. Buscar funções / mecânicas / código real",
            "4. Inspecionar classe ofuscada (ex: o.an3, o.a65)",
            "5. Extrair URLs, APIs, Endpoints e Base64",
            "6. Raio-X: Motor (.so), Proteções e Componentes",
            if (temSplits) "7. Extrair APK original (.apks)" else "7. Extrair APK original (.apk)"
        )

        AlertDialog.Builder(this)
            .setTitle("Studio: ${app.nome}")
            .setItems(opcoes) { _, which ->
                when (which) {
                    0 -> abrirEstudioRecriacaoApk(app)
                    1 -> gerarProjetoFonteBlueprint(app)
                    2 -> abrirBuscadorDeFuncoes(app.nome, app.pacote, app.sourceDir)
                    3 -> abrirInspetorDeClasse(app.nome, app.sourceDir)
                    4 -> extrairEndpointsESegredos(app.nome, app.sourceDir)
                    5 -> raioXArquiteturaEProtecoes(app.nome, app.pacote, app.sourceDir)
                    6 -> {
                        appSelecionadoParaSalvar = app
                        val ext = if (temSplits) ".apks" else ".apk"
                        salvarArquivoLauncher.launch("${app.pacote}$ext")
                    }
                }
            }
            .show()
    }

    // =========================================================================
    // MÓDULO 1: ESTÚDIO DE RECRIAÇÃO & PATCHING REAL DE APK (DEX + ÍCONE + ASSINATURA)
    // =========================================================================
    private fun abrirEstudioRecriacaoApk(app: AppItem) {
        novoIconeUriSelecionado = null

        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 24)
        }

        val infoAviso = TextView(this).apply {
            text = "Modifique o APK diretamente no celular e gere um novo arquivo .apk assinado e pronto para instalar:"
            textSize = 13f
            setPadding(0, 0, 0, 16)
        }

        val inputTextoAntigo = EditText(this).apply {
            hint = "Texto original no DEX para substituir (opcional)"
        }

        val inputTextoNovo = EditText(this).apply {
            hint = "Novo texto que vai substituir o original"
        }

        val inputUrlAntiga = EditText(this).apply {
            hint = "URL / Servidor original (opcional, ex: https://api.antiga.com)"
        }

        val inputUrlNova = EditText(this).apply {
            hint = "Sua nova URL / Servidor (ex: https://meu-servidor.com)"
        }

        val txtIconeStatus = TextView(this).apply {
            text = "Ícone: Manter original do APK"
            textSize = 13f
            setPadding(0, 16, 0, 8)
        }

        val btnEscolherIcone = Button(this).apply {
            text = "Escolher Novo Ícone (.png) da Galeria"
            setOnClickListener {
                callbackIconeSelecionado = { uri ->
                    txtIconeStatus.text = "Novo ícone selecionado: ${uri.lastPathSegment}"
                }
                escolherIconeLauncher.launch(arrayOf("image/png", "image/*"))
            }
        }

        layout.addView(infoAviso)
        layout.addView(inputTextoAntigo)
        layout.addView(inputTextoNovo)
        layout.addView(inputUrlAntiga)
        layout.addView(inputUrlNova)
        layout.addView(txtIconeStatus)
        layout.addView(btnEscolherIcone)
        scroll.addView(layout)

        AlertDialog.Builder(this)
            .setTitle("Recriar APK: ${app.nome}")
            .setView(scroll)
            .setPositiveButton("Compilar e Assinar APK") { _, _ ->
                val substituicoes = mutableMapOf<String, String>()
                val tAntigo = inputTextoAntigo.text.toString()
                val tNovo = inputTextoNovo.text.toString()
                if (tAntigo.isNotEmpty()) substituicoes[tAntigo] = tNovo

                val uAntiga = inputUrlAntiga.text.toString().trim()
                val uNova = inputUrlNova.text.toString().trim()
                if (uAntiga.isNotEmpty()) substituicoes[uAntiga] = uNova

                recompilarEAssinarApk(app, substituicoes, novoIconeUriSelecionado)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun recompilarEAssinarApk(
        app: AppItem,
        substituicoesStrings: Map<String, String>,
        novoIconeUri: Uri?
    ) {
        Toast.makeText(this, "Reescrevendo DEX, empacotando e assinando APK...", Toast.LENGTH_LONG).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val workDir = File(cacheDir, "rebuild_${System.currentTimeMillis()}").apply { mkdirs() }
                val unsignedApk = File(workDir, "unsigned.apk")
                val signedApk = File(workDir, "${app.pacote}_modificado.apk")

                val novoIconeBytes = novoIconeUri?.let { uri ->
                    contentResolver.openInputStream(uri)?.use { it.readBytes() }
                }

                // 1. Se houver substituições de texto/URLs, reescreve o classes.dex via DexRewriter
                val dexModificados = mutableMapOf<String, File>()
                if (substituicoesStrings.isNotEmpty()) {
                    val container = DexFileFactory.loadDexContainer(File(app.sourceDir), Opcodes.getDefault())
                    val rewriter = DexRewriter(object : RewriterModule() {
                        override fun getStringReferenceRewriter(rewriters: Rewriters): Rewriter<StringReference> {
                            return Rewriter { ref ->
                                var valor = ref.string
                                substituicoesStrings.forEach { (de, para) ->
                                    if (valor.contains(de)) {
                                        valor = valor.replace(de, para)
                                    }
                                }
                                if (valor == ref.string) ref else object : StringReference {
                                    override fun getString(): String = valor
                                    override fun compareTo(other: CharSequence): Int = valor.compareTo(other.toString())
                                    override fun length(): Int = valor.length
                                    override fun get(index: Int): Char = valor[index]
                                    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
                                        valor.subSequence(startIndex, endIndex)
                                    override fun equals(other: Any?): Boolean =
                                        (other is StringReference && valor == other.string) || valor == other
                                    override fun hashCode(): Int = valor.hashCode()
                                    override fun toString(): String = valor
                                    override fun validateReference() {}
                                }
                            }
                        }
                    })

                    for (entryName in container.dexEntryNames) {
                        val dexOriginal = container.getEntry(entryName)?.dexFile ?: continue
                        val dexReescrito = rewriter.dexFileRewriter.rewrite(dexOriginal)
                        val arquivoDexSaida = File(workDir, entryName)
                        DexFileFactory.writeDexFile(arquivoDexSaida.absolutePath, dexReescrito)
                        dexModificados[entryName] = arquivoDexSaida
                    }
                }

                // 2. Reconstrói o arquivo ZIP do APK removendo assinaturas antigas (META-INF/)
                ZipFile(File(app.sourceDir)).use { zipIn ->
                    ZipOutputStream(FileOutputStream(unsignedApk)).use { zipOut ->
                        val entries = zipIn.entries()
                        while (entries.hasMoreElements()) {
                            val entry = entries.nextElement()
                            val nome = entry.name

                            // Ignora assinatura antiga para assinar novamente
                            if (nome.startsWith("META-INF/") &&
                                (nome.endsWith(".SF") || nome.endsWith(".RSA") || nome.endsWith(".DSA") || nome == "META-INF/MANIFEST.MF")
                            ) {
                                continue
                            }

                            val bytesParaGravar: ByteArray = when {
                                dexModificados.containsKey(nome) -> dexModificados[nome]!!.readBytes()
                                novoIconeBytes != null &&
                                    (nome.contains("ic_launcher") && nome.endsWith(".png")) -> novoIconeBytes
                                else -> zipIn.getInputStream(entry).use { it.readBytes() }
                            }

                            val novaEntry = ZipEntry(nome)
                            // resources.arsc e bibliotecas .so devem ser gravados sem compressão (STORED) no Android 11+
                            if (nome == "resources.arsc" || nome.endsWith(".so")) {
                                novaEntry.method = ZipEntry.STORED
                                novaEntry.size = bytesParaGravar.size.toLong()
                                novaEntry.compressedSize = bytesParaGravar.size.toLong()
                                val crc = CRC32().apply { update(bytesParaGravar) }
                                novaEntry.crc = crc.value
                            }
                            zipOut.putNextEntry(novaEntry)
                            zipOut.write(bytesParaGravar)
                            zipOut.closeEntry()
                        }
                    }
                }

                // 3. Assina o APK gerado usando chave RSA gerada localmente via apksig
                assinarApkComChaveLocal(unsignedApk, signedApk)

                withContext(Dispatchers.Main) {
                    arquivoGeradoParaExportar = signedApk
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("APK Recriado com Sucesso!")
                        .setMessage("O novo APK foi compilado e assinado digitalmente.\n\nNota: Desinstale o app original antes de instalar a versão modificada (pois a assinatura mudou).")
                        .setPositiveButton("Salvar .APK agora") { _, _ ->
                            salvarArquivoLauncher.launch("${app.pacote}_recriado.apk")
                        }
                        .setNegativeButton("Fechar", null)
                        .show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Erro ao recriar APK: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun assinarApkComChaveLocal(apkEntrada: File, apkSaida: File) {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val keyPair = kpg.generateKeyPair()
        val cert = gerarCertificadoAutoAssinado(keyPair.private, keyPair.public)

        val signerConfig = ApkSigner.SignerConfig.Builder(
            "AndroidReverseKey",
            keyPair.private,
            listOf(cert)
        ).build()

        val signer = ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(apkEntrada)
            .setOutputApk(apkSaida)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()

        signer.sign()
    }

    private fun gerarCertificadoAutoAssinado(privateKey: PrivateKey, publicKey: java.security.PublicKey): X509Certificate {
        // Utiliza Sun/Android X509CertImpl ou BouncyCastle se presente; fallback compatível com Android API 26+
        val certGenClass = Class.forName("sun.security.x509.CertAndKeyGen")
        val certGen = certGenClass.getConstructor(String::class.java, String::class.java)
            .newInstance("RSA", "SHA256WithRSA")
        certGenClass.getMethod("generate", Int::class.javaPrimitiveType).invoke(certGen, 2048)
        val x500NameClass = Class.forName("sun.security.x509.X500Name")
        val principal = x500NameClass.getConstructor(String::class.java).newInstance("CN=ApkReverseStudio, O=CustomBuild")
        return certGenClass.getMethod("getSelfCertificate", x500NameClass, Date::class.java, Long::class.javaPrimitiveType)
            .invoke(certGen, principal, Date(), 365L * 24 * 60 * 60 * 10) as X509Certificate
    }

    // =========================================================================
    // MÓDULO 2: GERADOR DE PROJETO FONTE (ENGENHARIA REVERSA -> PROJETO GITHUB/KOTLIN)
    // =========================================================================
    private fun gerarProjetoFonteBlueprint(app: AppItem) {
        Toast.makeText(this, "Extraindo estrutura e gerando projeto fonte...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val workDir = File(cacheDir, "blueprint_${System.currentTimeMillis()}").apply { mkdirs() }
                val zipProjeto = File(workDir, "${app.pacote}_projeto_recriado.zip")

                val pkgFull = packageManager.getPackageArchiveInfo(
                    app.sourceDir,
                    PackageManager.GET_ACTIVITIES or PackageManager.GET_PERMISSIONS
                )

                val telas = pkgFull?.activities?.map { it.name.substringAfterLast('.') } ?: listOf("MainActivity")
                val permissoes = pkgFull?.requestedPermissions?.toList() ?: emptyList()

                val manifestGerado = buildString {
                    appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
                    appendLine("""<manifest xmlns:android="http://schemas.android.com/apk/res/android">""")
                    permissoes.forEach { perm ->
                        appendLine("""    <uses-permission android:name="$perm" />""")
                    }
                    appendLine("""    <application android:label="${app.nome} Clone" android:theme="@style/Theme.AppCompat.Light.DarkActionBar">""")
                    telas.forEachIndexed { index, tela ->
                        if (index == 0) {
                            appendLine("""        <activity android:name=".$tela" android:exported="true">""")
                            appendLine("""            <intent-filter>""")
                            appendLine("""                <action android:name="android.intent.action.MAIN" />""")
                            appendLine("""                <category android:name="android.intent.category.LAUNCHER" />""")
                            appendLine("""            </intent-filter>""")
                            appendLine("""        </activity>""")
                        } else {
                            appendLine("""        <activity android:name=".$tela" android:exported="false" />""")
                        }
                    }
                    appendLine("""    </application>""")
                    appendLine("""</manifest>""")
                }

                // Extrai também um resumo da arquitetura DEX para guiar a recriação
                val container = DexFileFactory.loadDexContainer(File(app.sourceDir), Opcodes.getDefault())
                val classesProprias = mutableListOf<String>()
                for (entryName in container.dexEntryNames) {
                    val dexFile = container.getEntry(entryName)?.dexFile ?: continue
                    for (c in dexFile.classes) {
                        val nome = c.type.removePrefix("L").removeSuffix(";").replace('/', '.')
                        if (!ehBibliotecaExterna(nome)) {
                            classesProprias.add("$nome (${c.methods.count()} métodos, ${c.fields.count()} variáveis)")
                        }
                    }
                }

                ZipOutputStream(FileOutputStream(zipProjeto)).use { zip ->
                    zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
                    zip.write(manifestGerado.toByteArray())
                    zip.closeEntry()

                    val guiaArquitetura = buildString {
                        appendLine("# Engenharia Reversa: ${app.nome} (${app.pacote})")
                        appendLine("\n## Telas (Activities) detectadas: ${telas.size}")
                        telas.forEach { appendLine("- $it") }
                        appendLine("\n## Classes de Lógica do App: ${classesProprias.size}")
                        classesProprias.take(300).forEach { appendLine("- $it") }
                    }
                    zip.putNextEntry(ZipEntry("ARQUITETURA_REVERSA.md"))
                    zip.write(guiaArquitetura.toByteArray())
                    zip.closeEntry()

                    // Extrai todos os ícones e imagens PNG do APK original para você reutilizar
                    ZipFile(File(app.sourceDir)).use { originalZip ->
                        val entries = originalZip.entries()
                        while (entries.hasMoreElements()) {
                            val entry = entries.nextElement()
                            if (entry.name.startsWith("res/") && entry.name.endsWith(".png")) {
                                zip.putNextEntry(ZipEntry("assets_extraidos/${entry.name.substringAfterLast('/')}"))
                                originalZip.getInputStream(entry).use { it.copyTo(zip) }
                                zip.closeEntry()
                            }
                        }
                    }
                }

                withContext(Dispatchers.Main) {
                    arquivoGeradoParaExportar = zipProjeto
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Projeto Fonte Gerado!")
                        .setMessage("O pacote ZIP contém:\n• AndroidManifest.xml reconstruído\n• Mapa completo de telas e classes (ARQUITETURA_REVERSA.md)\n• Todos os ícones e imagens PNG extraídos do app.")
                        .setPositiveButton("Salvar Projeto (.zip)") { _, _ ->
                            salvarArquivoLauncher.launch("${app.pacote}_projeto.zip")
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

    private fun exportarArquivoGeradoParaUri(arquivo: File, destinoUri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                contentResolver.openOutputStream(destinoUri)?.use { out ->
                    FileInputStream(arquivo).use { it.copyTo(out) }
                }
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Arquivo salvo com sucesso!", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Erro ao salvar: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // =========================================================================
    // MÓDULOS 3, 4, 5 E 6: INSPEÇÃO DEX, ENDPOINTS, RAIO-X E BUSCA
    // =========================================================================
    private fun processarApkExterno(uri: Uri) {
        Toast.makeText(this, "Carregando APK para análise...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val tempFile = File(cacheDir, "temp_reverse.apk")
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

                val appExterno = AppItem(
                    nome = nomeDetectado,
                    pacote = pacoteDetectado,
                    sourceDir = tempFile.absolutePath,
                    splitDirs = null,
                    isSystem = false
                )

                withContext(Dispatchers.Main) {
                    mostrarMenuEngenhariaReversa(appExterno)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Erro: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun abrirInspetorDeClasse(nomeApp: String, caminhoApk: String) {
        val inputClasse = EditText(this).apply {
            hint = "Ex: o.an3, o.a65, HomeScreenKt, NavigationController"
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
            addView(inputClasse)
        }

        AlertDialog.Builder(this)
            .setTitle("Inspecionar Classe em $nomeApp")
            .setMessage("Digite o nome completo ou parcial da classe (ex: o.an3 ou a65) para extrair todas as variáveis e métodos dela:")
            .setView(layout)
            .setPositiveButton("Descompilar Classe") { _, _ ->
                val alvo = inputClasse.text.toString().trim()
                if (alvo.isNotEmpty()) {
                    buscarClasseEspecifica(caminhoApk, alvo)
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun buscarClasseEspecifica(caminhoApk: String, alvo: String) {
        Toast.makeText(this, "Procurando classe '$alvo'...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val alvoLower = alvo.lowercase()
                val classesEncontradas = mutableListOf<ClassDef>()
                val container = DexFileFactory.loadDexContainer(File(caminhoApk), Opcodes.getDefault())

                for (entryName in container.dexEntryNames) {
                    val dexFile = container.getEntry(entryName)?.dexFile ?: continue
                    for (classDef in dexFile.classes) {
                        val nomeClasse = classDef.type.removePrefix("L").removeSuffix(";").replace('/', '.')
                        if (nomeClasse.lowercase() == alvoLower ||
                            nomeClasse.substringAfterLast('.').lowercase() == alvoLower ||
                            nomeClasse.lowercase().contains(alvoLower)
                        ) {
                            classesEncontradas.add(classDef)
                            if (classesEncontradas.size >= 60) break
                        }
                    }
                    if (classesEncontradas.size >= 60) break
                }

                withContext(Dispatchers.Main) {
                    if (classesEncontradas.isEmpty()) {
                        Toast.makeText(this@MainActivity, "Nenhuma classe encontrada para '$alvo'.", Toast.LENGTH_LONG).show()
                    } else if (classesEncontradas.size == 1) {
                        exibirClasseCompleta(classesEncontradas.first())
                    } else {
                        val nomes = classesEncontradas.map {
                            val n = it.type.removePrefix("L").removeSuffix(";").replace('/', '.')
                            "$n (${it.methods.count()} métodos)"
                        }.toTypedArray()
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("Classes encontradas (${classesEncontradas.size})")
                            .setItems(nomes) { _, idx ->
                                exibirClasseCompleta(classesEncontradas[idx])
                            }
                            .setNegativeButton("Fechar", null)
                            .show()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Erro: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun exibirClasseCompleta(classDef: ClassDef) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val nomeClasse = classDef.type.removePrefix("L").removeSuffix(";").replace('/', '.')
                val superClasse = classDef.superclass?.removePrefix("L")?.removeSuffix(";")?.replace('/', '.') ?: "Object"

                val stringWriter = StringWriter()
                val options = BaksmaliOptions()
                val classDefinition = ClassDefinition(options, classDef)
                val writer = BaksmaliWriter(stringWriter)
                classDefinition.writeTo(writer)
                writer.flush()
                val smaliCompleto = stringWriter.toString()

                val saida = buildString {
                    appendLine("// ==========================================")
                    appendLine("// CLASSE: $nomeClasse")
                    appendLine("// HERDA DE: $superClasse")
                    appendLine("// ==========================================\n")

                    appendLine("// === VARIÁVEIS / CAMPOS DA CLASSE ===")
                    classDef.fields.forEach { field ->
                        val tipo = formatarTipoSmali(field.type)
                        appendLine("var ${field.name}: $tipo")
                    }

                    appendLine("\n// === MÉTODOS DA CLASSE (${classDef.methods.count()}) ===")
                    classDef.methods.forEach { m ->
                        val params = m.parameterTypes.joinToString(", ") { formatarTipoSmali(it.toString()) }
                        val ret = formatarTipoSmali(m.returnType)
                        appendLine("fun ${m.name}($params): $ret")
                    }

                    appendLine("\n// === CÓDIGO SMALI COMPLETO DA CLASSE ===")
                    appendLine(smaliCompleto)
                }

                withContext(Dispatchers.Main) {
                    exibirDialogTexto("Classe: ${nomeClasse.substringAfterLast('.')}", saida, "Copiar Classe")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Erro ao descompilar: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun extrairEndpointsESegredos(nomeApp: String, caminhoApk: String) {
        Toast.makeText(this, "Extraindo URLs, APIs e Base64 do DEX...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val urls = mutableSetOf<String>()
                val rotasApi = mutableSetOf<String>()
                val base64Decodificados = mutableSetOf<String>()
                val chavesSuspeitas = mutableSetOf<String>()

                val regexBase64 = Regex("^[A-Za-z0-9+/]{12,}={0,2}$")
                val container = DexFileFactory.loadDexContainer(File(caminhoApk), Opcodes.getDefault())

                for (entryName in container.dexEntryNames) {
                    val dexFile = container.getEntry(entryName)?.dexFile ?: continue
                    for (classDef in dexFile.classes) {
                        val nomeClasse = classDef.type.removePrefix("L").removeSuffix(";").replace('/', '.')
                        if (ehBibliotecaExterna(nomeClasse)) continue

                        for (method in classDef.methods) {
                            val impl = method.implementation ?: continue
                            for (inst in impl.instructions) {
                                if (inst is ReferenceInstruction && inst.reference is StringReference) {
                                    val s = (inst.reference as StringReference).string.trim()
                                    if (s.isEmpty()) continue

                                    if (s.startsWith("http://") || s.startsWith("https://") || s.startsWith("ws://") || s.startsWith("wss://")) {
                                        urls.add("$s  [${nomeClasse.substringAfterLast('.')}.${method.name}()]")
                                    } else if ((s.startsWith("/") || s.contains("/api/") || s.contains("/v1/") || s.contains("/v2/")) && s.length in 4..100 && !s.contains(" ")) {
                                        rotasApi.add("$s  [${nomeClasse.substringAfterLast('.')}.${method.name}()]")
                                    } else if (s.startsWith("AIza") || s.contains("Bearer ") || s.contains("api_key") || s.contains("secret")) {
                                        chavesSuspeitas.add("$s  [${nomeClasse.substringAfterLast('.')}]")
                                    } else if (regexBase64.matches(s)) {
                                        try {
                                            val decoded = String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8)
                                            if (decoded.length >= 4 && decoded.all { it.code in 32..126 }) {
                                                base64Decodificados.add("\"$s\"  ==>  \"$decoded\"  [${nomeClasse.substringAfterLast('.')}]")
                                            }
                                        } catch (_: Exception) {}
                                    }
                                }
                            }
                        }
                    }
                }

                val relatorio = buildString {
                    appendLine("=== URLS E SERVIDORES ENCONTRADOS (${urls.size}) ===")
                    if (urls.isEmpty()) appendLine("Nenhuma URL em texto puro (pode estar ofuscada com StringFog).")
                    else urls.sorted().forEach { appendLine("• $it") }

                    appendLine("\n=== ROTAS DE API / ENDPOINTS (${rotasApi.size}) ===")
                    if (rotasApi.isEmpty()) appendLine("Nenhuma rota encontrada.")
                    else rotasApi.sorted().take(80).forEach { appendLine("• $it") }

                    appendLine("\n=== CHAVES / TOKENS (${chavesSuspeitas.size}) ===")
                    if (chavesSuspeitas.isEmpty()) appendLine("Nenhuma chave exposta encontrada.")
                    else chavesSuspeitas.sorted().forEach { appendLine("🔑 $it") }

                    appendLine("\n=== STRINGS BASE64 DECODIFICADAS (${base64Decodificados.size}) ===")
                    if (base64Decodificados.isEmpty()) appendLine("Nenhuma string Base64 legível encontrada.")
                    else base64Decodificados.sorted().take(80).forEach { appendLine("• $it") }
                }

                withContext(Dispatchers.Main) {
                    exibirDialogTexto("APIs & Segredos: $nomeApp", relatorio, "Copiar Relatório")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Erro: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun raioXArquiteturaEProtecoes(nomeApp: String, pacoteApp: String, caminhoApk: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val libsNativas = mutableListOf<String>()
                var dexCount = 0
                var temAssetsPck = false

                ZipFile(File(caminhoApk)).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        when {
                            entry.name.endsWith(".so") -> libsNativas.add(entry.name.substringAfterLast('/'))
                            entry.name.endsWith(".dex") -> dexCount++
                            entry.name.endsWith(".pck") -> temAssetsPck = true
                        }
                    }
                }

                val unicasSo = libsNativas.distinct().sorted()
                val protecoesDetectadas = mutableSetOf<String>()

                val container = DexFileFactory.loadDexContainer(File(caminhoApk), Opcodes.getDefault())
                for (entryName in container.dexEntryNames) {
                    val dexFile = container.getEntry(entryName)?.dexFile ?: continue
                    for (classDef in dexFile.classes) {
                        val cls = classDef.type
                        if (cls.contains("StringFog")) protecoesDetectadas.add("🛡️ StringFog (Criptografia de Strings no código)")
                        if (cls.contains("RootBeer") || cls.contains("SafetyNet") || cls.contains("PlayIntegrity")) {
                            protecoesDetectadas.add("🛡️ Detecção de Root / Integridade do aparelho")
                        }
                        if (cls.contains("CertificatePinner")) {
                            protecoesDetectadas.add("🛡️ SSL Pinning (Bloqueio de interceptação de tráfego HTTPS)")
                        }
                    }
                }

                val pkgFull = packageManager.getPackageArchiveInfo(
                    caminhoApk,
                    PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS
                )

                val motor = when {
                    unicasSo.any { it.contains("libil2cpp.so") || it.contains("libunity.so") } -> "Unity Engine (IL2CPP C# -> C++ nativo)"
                    unicasSo.any { it.contains("libgodot") } || temAssetsPck -> "Godot Engine (GDScript / C# + .pck)"
                    unicasSo.any { it.contains("libUE4.so") || it.contains("libUnreal.so") } -> "Unreal Engine (C++ nativo)"
                    unicasSo.any { it.contains("libflutter.so") } -> "Flutter (Dart compilado em libapp.so)"
                    unicasSo.any { it.contains("libreactnative") || it.contains("libhermes") } -> "React Native (JavaScript / Hermes)"
                    else -> "Android Nativo (Kotlin / Java DEX)"
                }

                val relatorio = buildString {
                    appendLine("Pacote: $pacoteApp")
                    appendLine("Arquivos DEX: $dexCount")
                    appendLine("Motor / Framework: $motor\n")

                    appendLine("=== PROTEÇÕES & OFUSCAÇÃO (${protecoesDetectadas.size}) ===")
                    if (protecoesDetectadas.isEmpty()) appendLine("• Nenhuma proteção especial detectada (apenas ProGuard/R8 padrão).")
                    else protecoesDetectadas.forEach { appendLine(it) }

                    appendLine("\n=== TELAS / ACTIVITIES (${pkgFull?.activities?.size ?: 0}) ===")
                    pkgFull?.activities?.forEach { appendLine("• ${it.name}") }

                    appendLine("\n=== SERVIÇOS EM SEGUNDO PLANO (${pkgFull?.services?.size ?: 0}) ===")
                    pkgFull?.services?.forEach { appendLine("• ${it.name}") }

                    appendLine("\n=== BIBLIOTECAS NATIVAS .SO (${unicasSo.size}) ===")
                    if (unicasSo.isEmpty()) appendLine("• Nenhuma biblioteca nativa.")
                    else unicasSo.forEach { appendLine("• $it") }
                }

                withContext(Dispatchers.Main) {
                    exibirDialogTexto("Raio-X: $nomeApp", relatorio, "Copiar Raio-X")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Erro: ${e.message}", Toast.LENGTH_LONG).show()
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
            hint = "Ex: moedas, an3, a65, login, Rewarded..."
        }

        val checkApenasApp = CheckBox(this).apply {
            text = if (pacoteApp.isNotEmpty()) {
                "Buscar apenas no pacote base ($pacoteApp)"
            } else {
                "Buscar apenas no pacote base (ignorar SDKs)"
            }
            isChecked = true
            setPadding(0, 16, 0, 8)
        }

        val btnListarTodasApp = Button(this).apply {
            text = "Listar TODAS as funções do pacote base"
        }

        val sugestoes = TextView(this).apply {
            text = "Dica: Se o app usa ofuscação (classes em 'o/'), desmarque a caixa acima para buscar por nomes como 'an3' ou 'a65'."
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
            "android.", "androidx.", "kotlin.", "kotlinx.", "java.", "javax.", "dalvik.",
            "com.google.", "com.appsflyer.", "com.applovin.", "com.unity3d.", "com.facebook.",
            "com.ironsource.", "com.vungle.", "com.mbridge.", "com.bytedance.", "com.chartboost.",
            "com.inmobi.", "com.adjust.", "com.amazon.", "com.apm.", "com.fyber.",
            "com.smaato.", "com.pubmatic.", "com.criteo.", "com.verve.", "com.taboola.",
            "com.outbrain.", "coil.", "okhttp3.", "okio.", "retrofit2.",
            "org.jetbrains.", "org.slf4j.", "io.reactivex."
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
            "Listando funções de $prefixoBase..."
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
                                        motivoMatch = "Pacote ($prefixoBase)",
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
                        Toast.makeText(
                            this@MainActivity,
                            "Nada encontrado para '$consultaOriginal'. Tente desmarcar o filtro de pacote base ou usar o Inspetor de Classe.",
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
            "${it.metodoNome}()  [${it.motivoMatch}]\nClasse: ${it.classeNome}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Funções Encontradas (${lista.size})")
            .setItems(itens) { _, index ->
                exibirCodigoDaFuncao(lista[index])
            }
            .setNegativeButton("Fechar", null)
            .show()
    }

    private fun formatarTipoSmali(tipo: String): String {
        return when (tipo) {
            "V" -> "Unit"
            "Z" -> "Boolean"
            "B" -> "Byte"
            "S" -> "Short"
            "C" -> "Char"
            "I" -> "Int"
            "J" -> "Long"
            "F" -> "Float"
            "D" -> "Double"
            else -> if (tipo.startsWith("[")) {
                "Array<${formatarTipoSmali(tipo.substring(1))}>"
            } else {
                tipo.removePrefix("L").removeSuffix(";").substringAfterLast('/')
            }
        }
    }

    private fun exibirCodigoDaFuncao(item: MetodoEncontrado) {
        Toast.makeText(this, "Descompilando método...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val mod = AccessFlags.getAccessFlagsForMethod(item.method.accessFlags).joinToString(" ") { it.toString() }
                val params = item.method.parameterTypes.mapIndexed { idx, t ->
                    "p$idx: ${formatarTipoSmali(t.toString())}"
                }.joinToString(", ")
                val retorno = formatarTipoSmali(item.method.returnType)

                val resumoLogico = buildString {
                    appendLine("// === ASSINATURA RECONSTRUÍDA (KOTLIN/JAVA) ===")
                    appendLine("$mod fun ${item.metodoNome}($params): $retorno\n")
                    appendLine("// === FLUXO LÓGICO E CONSTANTES ===")

                    val impl = item.method.implementation
                    if (impl == null) {
                        appendLine("// Método abstrato ou nativo (.so)")
                    } else {
                        for (inst in impl.instructions) {
                            if (inst is NarrowLiteralInstruction) {
                                val num = inst.narrowLiteral
                                if (num !in -1..1) {
                                    appendLine("número constante -> $num (0x${num.toString(16)})")
                                }
                            }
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
                    appendLine("// Encontrado por: ${item.motivoMatch}\n")
                    appendLine(resumoLogico)
                    appendLine("\n// === CÓDIGO REAL (BYTECODE SMALI) ===")
                    appendLine(blocoMetodo)
                }

                withContext(Dispatchers.Main) {
                    exibirDialogTexto("Código: ${item.metodoNome}()", saidaFinal, "Copiar Código")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Erro: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun exibirDialogTexto(titulo: String, conteudo: String, textoBotaoCopiar: String) {
        val scroll = ScrollView(this)
        val tv = TextView(this).apply {
            text = conteudo
            textSize = 12f
            setPadding(32, 32, 32, 32)
            setTextIsSelectable(true)
        }
        scroll.addView(tv)

        AlertDialog.Builder(this)
            .setTitle(titulo)
            .setView(scroll)
            .setPositiveButton(textoBotaoCopiar) { _, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("ReverseOutput", conteudo))
                Toast.makeText(this, "Copiado para a área de transferência!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Fechar", null)
            .show()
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
