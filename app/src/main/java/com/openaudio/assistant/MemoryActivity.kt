package com.openaudio.assistant

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.materialswitch.MaterialSwitch
import com.openaudio.assistant.core.Config
import com.openaudio.assistant.core.Db
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 记忆管理：
 *  - 长期记忆逐条列表：点条目=编辑，条目右侧「删除」按钮=删除（带确认）
 *  - 顶栏「添加」：选类型（定时/计划任务、个人情况、偏好习惯、其他）+ 填内容
 *  - 自动提取开关：对话后由大模型自动总结值得记住的信息（source=auto）
 *  - 全部记忆会注入每次对话的 LLM 上下文（见 Memory.buildLlmMessages），
 *    柚子据此记住你的定时/计划任务与个人情况；数据仅存本机。
 */
class MemoryActivity : AppCompatActivity() {

    companion object {
        /** 单档案（与服务/聊天页一致） */
        private const val PROFILE = 1L

        /** 手动记忆类型（存 source 列；自动提取的为 "auto"） */
        private val TYPES = listOf("定时/计划任务", "个人情况", "偏好习惯", "其他")
        private val TYPE_COLORS = mapOf(
            "定时/计划任务" to R.color.primary,
            "个人情况" to R.color.accent_end,
            "偏好习惯" to R.color.status_ok
        )
    }

    private lateinit var db: Db
    private lateinit var adapter: MemAdapter
    private lateinit var tvEmpty: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_memory)
        ThemeEngine.apply(this)   // 主题强调色 + 屏幕方向（仅本应用）
        db = Db.get(this)

        findViewById<TextView>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<TextView>(R.id.tvTopTitle).text = getString(R.string.memory_title)
        findViewById<Button>(R.id.btnMemAdd).setOnClickListener { showEditor(null) }

        findViewById<MaterialSwitch>(R.id.swAutoExtract).apply {
            isChecked = Config.autoExtract
            setOnCheckedChangeListener { _, c -> Config.putB(Config.K_MEM_EXTRACT, c) }
        }

        val rv = findViewById<RecyclerView>(R.id.rvMemories)
        tvEmpty = findViewById(R.id.tvEmpty)
        adapter = MemAdapter()
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter
        refresh()
    }

    private fun refresh() {
        val items = db.listMemories(PROFILE)
        adapter.replaceAll(items)
        tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
    }

    /** 添加 / 编辑记忆（item 为 null = 新增；点条目即编辑） */
    private fun showEditor(item: Db.MemoryItem?) {
        val view = layoutInflater.inflate(R.layout.dialog_memory_edit, null)
        val spType = view.findViewById<Spinner>(R.id.spMemType)
        spType.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, TYPES)
        // 编辑已有条目：已知类型预选；auto/未知类型默认「其他」
        val known = TYPES.indexOf(item?.source)
        spType.setSelection(if (known >= 0) known else TYPES.size - 1)
        val etContent = view.findViewById<EditText>(R.id.etMemContent)
        etContent.setText(item?.content ?: "")

        AlertDialog.Builder(this)
            .setTitle(if (item == null) "添加记忆" else "编辑记忆")
            .setView(view)
            .setPositiveButton("保存") { _, _ ->
                val content = etContent.text.toString().trim()
                if (content.isEmpty()) {
                    Toast.makeText(this, "内容不能为空", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val type = TYPES[spType.selectedItemPosition]
                if (item == null) {
                    db.addMemory(PROFILE, content, type)
                } else {
                    db.updateMemory(item.id, content, type)
                }
                refresh()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDelete(item: Db.MemoryItem) {
        AlertDialog.Builder(this)
            .setTitle("删除这条记忆？")
            .setMessage(item.content)
            .setPositiveButton("删除") { _, _ ->
                db.deleteMemory(item.id)
                refresh()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------------- 列表 ----------------

    private inner class MemAdapter : RecyclerView.Adapter<MemAdapter.VH>() {
        private val items = ArrayList<Db.MemoryItem>()
        private val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)

        fun replaceAll(list: List<Db.MemoryItem>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_memory, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val m = items[position]
            val label = if (m.source == "auto") "自动提取" else m.source
            holder.type.text = label
            holder.type.setTextColor(
                ContextCompat.getColor(
                    this@MemoryActivity,
                    TYPE_COLORS[m.source] ?: R.color.text_secondary
                )
            )
            holder.time.text = fmt.format(Date(m.ts))
            holder.content.text = m.content
            holder.row.setOnClickListener { showEditor(m) }
            holder.edit.setOnClickListener { showEditor(m) }
            holder.delete.setOnClickListener { confirmDelete(m) }
        }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val row: View = v
            val type: TextView = v.findViewById(R.id.tvMemType)
            val time: TextView = v.findViewById(R.id.tvMemTime)
            val content: TextView = v.findViewById(R.id.tvMemContent)
            val edit: TextView = v.findViewById(R.id.tvMemEdit)
            val delete: TextView = v.findViewById(R.id.tvMemDelete)
        }
    }

    override fun onResume() {
        super.onResume()
        // 屏幕方向/主题即时刷新（从通用设置改方向返回本页时生效）
        ThemeEngine.apply(this)
    }
}
