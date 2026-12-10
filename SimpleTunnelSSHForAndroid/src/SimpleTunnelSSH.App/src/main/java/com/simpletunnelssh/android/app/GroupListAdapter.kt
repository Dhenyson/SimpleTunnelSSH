package com.simpletunnelssh.android.app

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.switchmaterial.SwitchMaterial
import com.simpletunnelssh.android.core.models.TunnelGroup
import com.simpletunnelssh.android.core.models.TunnelRuntimeSnapshot
import java.util.UUID

class GroupListAdapter(
    private val onGroupSelected: (TunnelGroup) -> Unit,
    private val onGroupToggled: (TunnelGroup, Boolean) -> Unit,
) : RecyclerView.Adapter<GroupListAdapter.GroupViewHolder>() {
    private var items: List<TunnelGroup> = emptyList()
    private var selectedGroupId: UUID? = null
    private var runtimeSnapshot: TunnelRuntimeSnapshot = TunnelRuntimeSnapshot.idle()

    fun submit(items: List<TunnelGroup>, selectedGroupId: UUID?, runtimeSnapshot: TunnelRuntimeSnapshot) {
        this.items = items
        this.selectedGroupId = selectedGroupId
        this.runtimeSnapshot = runtimeSnapshot
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GroupViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_group, parent, false)
        return GroupViewHolder(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: GroupViewHolder, position: Int) {
        holder.bind(items[position])
    }

    inner class GroupViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val cardView: MaterialCardView = view.findViewById(R.id.groupCardView)
        private val nameTextView: TextView = view.findViewById(R.id.groupNameTextView)
        private val summaryTextView: TextView = view.findViewById(R.id.groupSummaryTextView)
        private val portListTextView: TextView = view.findViewById(R.id.groupPortListTextView)
        private val toggleSwitch: SwitchMaterial = view.findViewById(R.id.groupEnabledSwitch)

        fun bind(group: TunnelGroup) {
            nameTextView.text = group.name
            summaryTextView.text = itemView.context.getString(
                R.string.group_summary,
                group.ports.size,
                group.ports.count { it.isEnabled },
            )
            portListTextView.text = group.ports.joinToString(separator = ", ") {
                "${it.localPort}:${it.remoteHost}:${it.remotePort}"
            }.ifBlank { itemView.context.getString(R.string.group_port_list_empty) }
            toggleSwitch.setOnCheckedChangeListener(null)
            toggleSwitch.isChecked = group.isEnabled
            toggleSwitch.setOnCheckedChangeListener { _, isChecked -> onGroupToggled(group, isChecked) }
            cardView.strokeWidth = if (selectedGroupId == group.id) itemView.resources.getDimensionPixelSize(R.dimen.selected_stroke_width) else 0
            cardView.setOnClickListener { onGroupSelected(group) }
        }
    }
}
