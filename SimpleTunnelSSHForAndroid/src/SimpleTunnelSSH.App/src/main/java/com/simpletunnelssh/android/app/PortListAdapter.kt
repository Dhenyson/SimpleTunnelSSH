package com.simpletunnelssh.android.app

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.switchmaterial.SwitchMaterial
import com.simpletunnelssh.android.core.models.TunnelPort
import java.util.UUID

class PortListAdapter(
    private val onPortSelected: (TunnelPort) -> Unit,
    private val onPortToggled: (TunnelPort, Boolean) -> Unit,
) : RecyclerView.Adapter<PortListAdapter.PortViewHolder>() {
    private var items: List<TunnelPort> = emptyList()
    var selectedPortId: UUID? = null
        private set

    fun submit(items: List<TunnelPort>) {
        this.items = items
        if (items.none { it.id == selectedPortId }) {
            selectedPortId = items.firstOrNull()?.id
        }
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PortViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_port, parent, false)
        return PortViewHolder(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: PortViewHolder, position: Int) {
        holder.bind(items[position])
    }

    inner class PortViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val cardView: MaterialCardView = view.findViewById(R.id.portCardView)
        private val titleTextView: TextView = view.findViewById(R.id.portTitleTextView)
        private val summaryTextView: TextView = view.findViewById(R.id.portSummaryTextView)
        private val toggleSwitch: SwitchMaterial = view.findViewById(R.id.portEnabledSwitch)

        fun bind(port: TunnelPort) {
            titleTextView.text = port.description.ifBlank { itemView.context.getString(R.string.port_description_fallback, port.localPort) }
            summaryTextView.text = itemView.context.getString(
                R.string.port_summary,
                port.localPort,
                port.remoteHost,
                port.remotePort,
            )
            toggleSwitch.setOnCheckedChangeListener(null)
            toggleSwitch.isChecked = port.isEnabled
            toggleSwitch.setOnCheckedChangeListener { _, isChecked -> onPortToggled(port, isChecked) }
            cardView.strokeWidth = if (selectedPortId == port.id) itemView.resources.getDimensionPixelSize(R.dimen.selected_stroke_width) else 0
            cardView.setOnClickListener {
                selectedPortId = port.id
                notifyDataSetChanged()
                onPortSelected(port)
            }
        }
    }
}
