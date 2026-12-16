package com.example.aiglassdetector

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView

/** 목록 한 줄 (블루투스·와이파이 공용) */
data class Row(
    val key: String,
    val level: Level,
    val title: String,
    val subtitle: String,
    val detail: String,
    val stale: Boolean = false,
    val highlighted: Boolean = false,
    val sort: Int = 0,
    /** 왼쪽 종류 칸 (null 이면 숨김) */
    val typeIcon: String? = null,
    val typeName: String? = null,
    /** 신호 세기 0~100 (null 이면 막대 숨김) */
    val signal: Int? = null,
)

/**
 * 바뀐 줄만 다시 그리는 어댑터 (DiffUtil).
 * 예전처럼 매번 전체를 다시 그리지 않아서 깜빡임과 터치 누락이 줄어든다.
 */
class RowAdapter(private val onClick: (Row) -> Unit) : ListAdapter<Row, RowAdapter.VH>(Diff) {

    fun submit(list: List<Row>) = submitList(list)

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val typeColumn: View = v.findViewById(R.id.typeColumn)
        val typeIcon: TextView = v.findViewById(R.id.tvTypeIcon)
        val typeName: TextView = v.findViewById(R.id.tvTypeName)
        val badge: TextView = v.findViewById(R.id.tvBadge)
        val title: TextView = v.findViewById(R.id.tvTitle)
        val signalRow: View = v.findViewById(R.id.signalRow)
        val signalBar: ProgressBar = v.findViewById(R.id.pbSignal)
        val signalText: TextView = v.findViewById(R.id.tvSignal)
        val subtitle: TextView = v.findViewById(R.id.tvSubtitle)
        val detail: TextView = v.findViewById(R.id.tvDetail)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val vh = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false))
        vh.itemView.setOnClickListener {
            val pos = vh.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onClick(getItem(pos))
        }
        return vh
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val r = getItem(position)

        if (r.typeIcon != null) {
            h.typeColumn.visibility = View.VISIBLE
            h.typeIcon.text = r.typeIcon
            h.typeName.text = r.typeName ?: ""
        } else {
            h.typeColumn.visibility = View.GONE
        }

        h.badge.text = r.level.label
        h.badge.setBackgroundColor(r.level.color)
        h.title.text = r.title

        if (r.signal != null) {
            h.signalRow.visibility = View.VISIBLE
            h.signalBar.progress = r.signal
            h.signalBar.progressTintList = ColorStateList.valueOf(SignalUi.color(r.signal))
            h.signalText.text = r.signal.toString()
        } else {
            h.signalRow.visibility = View.GONE
        }

        h.subtitle.text = r.subtitle
        h.subtitle.visibility = if (r.subtitle.isBlank()) View.GONE else View.VISIBLE
        h.detail.text = r.detail
        h.detail.visibility = if (r.detail.isBlank()) View.GONE else View.VISIBLE
        h.itemView.alpha = if (r.stale) 0.45f else 1f
        h.itemView.setBackgroundColor(if (r.highlighted) 0x332196F3 else Color.TRANSPARENT)
    }

    private object Diff : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(a: Row, b: Row) = a.key == b.key
        override fun areContentsTheSame(a: Row, b: Row) = a == b
    }
}
