package com.localgemini.agent.ui

import android.app.AlertDialog
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.localgemini.agent.LocalGeminiApp
import com.localgemini.agent.agent.WorkspaceTool
import com.localgemini.agent.databinding.ActivityWorkspaceBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class WorkspaceActivity : AppCompatActivity() {

    private lateinit var b: ActivityWorkspaceBinding
    private var files: List<File> = emptyList()
    private var currentFile: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityWorkspaceBinding.inflate(layoutInflater)
        setContentView(b.root)

        refreshFileList()

        b.btnNewFile.setOnClickListener { showNewFileDialog() }
        b.btnSaveFile.setOnClickListener {
            val f = currentFile
            if (f == null) {
                Toast.makeText(this, "Pilih atau buat file dulu", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            f.writeText(b.etCodeEditor.text.toString())
            Toast.makeText(this, "Disimpan: ${f.name}", Toast.LENGTH_SHORT).show()
        }

        b.btnRunShell.setOnClickListener {
            val cmd = b.etShellCmd.text.toString().trim()
            if (cmd.isEmpty()) return@setOnClickListener
            b.tvShellOutput.text = "Menjalankan: $cmd ..."
            lifecycleScope.launch(Dispatchers.IO) {
                val out = WorkspaceTool.runShell(cmd)
                withContext(Dispatchers.Main) {
                    b.tvShellOutput.text = out
                    refreshFileList()
                }
            }
        }
    }

    private fun refreshFileList() {
        val root = LocalGeminiApp.instance.workspaceDir
        files = root.listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()
        val names = files.map { "${it.name} (${it.length()} B)" }
        b.lvFiles.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, names)
        b.lvFiles.setOnItemClickListener { _, _, pos, _ ->
            val f = files[pos]
            currentFile = f
            b.tvCurrentFile.text = "Workspace / ${f.name}"
            b.etCodeEditor.setText(f.readText())
        }
    }

    private fun showNewFileDialog() {
        val input = EditText(this).apply { hint = "contoh: main.py atau index.html" }
        AlertDialog.Builder(this)
            .setTitle("Buat File Baru")
            .setView(input)
            .setPositiveButton("Buat") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    val f = File(LocalGeminiApp.instance.workspaceDir, name)
                    f.parentFile?.mkdirs()
                    if (!f.exists()) f.writeText("")
                    currentFile = f
                    b.tvCurrentFile.text = "Workspace / ${f.name}"
                    b.etCodeEditor.setText("")
                    refreshFileList()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }
}
