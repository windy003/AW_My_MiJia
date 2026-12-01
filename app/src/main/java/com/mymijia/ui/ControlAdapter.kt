package com.mymijia.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.mymijia.databinding.ItemControlBinding
import com.mymijia.model.ManualControl

class ControlAdapter(
    private val onRun: (ManualControl) -> Unit,
) : RecyclerView.Adapter<ControlAdapter.Holder>() {

    private val data = mutableListOf<ManualControl>()

    fun submit(itemList: List<ManualControl>) {
        data.clear()
        data.addAll(itemList)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = data.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemControlBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(data[position])

    inner class Holder(
        private val binding: ItemControlBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ManualControl) {
            binding.name.text = item.name
            binding.card.setOnClickListener { onRun(item) }
        }
    }
}
