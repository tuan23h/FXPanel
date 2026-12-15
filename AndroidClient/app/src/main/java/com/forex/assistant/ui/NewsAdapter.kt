package com.forex.assistant.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.forex.assistant.R
import com.forex.assistant.model.NewsImpact
import com.forex.assistant.model.NewsItem

class NewsAdapter(
    private val onItemClick: (NewsItem) -> Unit
) : RecyclerView.Adapter<NewsAdapter.NewsViewHolder>() {

    private var items: List<NewsItem> = emptyList()

    fun submitList(newItems: List<NewsItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): NewsViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_news, parent, false)
        return NewsViewHolder(view)
    }

    override fun onBindViewHolder(holder: NewsViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class NewsViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvImpact: TextView = itemView.findViewById(R.id.tv_news_impact)
        private val tvCurrency: TextView = itemView.findViewById(R.id.tv_news_currency)
        private val tvType: TextView = itemView.findViewById(R.id.tv_news_type)
        private val tvTime: TextView = itemView.findViewById(R.id.tv_news_time)
        private val tvTitle: TextView = itemView.findViewById(R.id.tv_news_title)
        private val tvSummary: TextView = itemView.findViewById(R.id.tv_news_summary)

        fun bind(item: NewsItem) {
            tvTitle.text = item.title
            tvCurrency.text = item.currency
            tvType.text = item.source
            tvTime.text = item.timeLabel

            if (item.summary.isBlank()) {
                tvSummary.visibility = View.GONE
            } else {
                tvSummary.visibility = View.VISIBLE
                tvSummary.text = item.summary
            }

            val (impactLabel, impactColor) = when (item.impact) {
                NewsImpact.HIGH -> "QUAN TRỌNG" to Color.parseColor("#C81427")
                NewsImpact.MEDIUM -> "TRUNG BÌNH" to Color.parseColor("#E29323")
                NewsImpact.LOW -> "NHẸ" to Color.parseColor("#546E7A")
            }
            tvImpact.text = impactLabel
            tvImpact.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f
                setColor(impactColor)
            }

            val currencyColor = when (item.currency) {
                "XAU" -> Color.parseColor("#D48806")
                "USD" -> Color.parseColor("#2F6DB5")
                "EUR" -> Color.parseColor("#1D4E87")
                "GBP" -> Color.parseColor("#6A1B9A")
                "JPY" -> Color.parseColor("#00796B")
                else -> Color.parseColor("#455A64")
            }
            tvCurrency.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f
                setColor(currencyColor)
            }

            itemView.setOnClickListener { onItemClick(item) }
        }
    }
}
