package com.simpletunnelssh.android.app

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.simpletunnelssh.android.core.models.SshConnectionProfile
import com.simpletunnelssh.android.core.models.TunnelRuntimeSnapshot
import java.util.UUID

class ConnectionListAdapter(
    private val onConnectionSelected: (SshConnectionProfile) -> Unit,
) : RecyclerView.Adapter<ConnectionListAdapter.ConnectionViewHolder>() {
    private var items: List<SshConnectionProfile> = emptyList()
    private var selectedConnectionId: UUID? = null
    private var runtimeSnapshot: TunnelRuntimeSnapshot = TunnelRuntimeSnapshot.idle()

    fun submit(items: List<SshConnectionProfile>, selectedConnectionId: UUID?, runtimeSnapshot: TunnelRuntimeSnapshot) {
        this.items = items
        this.selectedConnectionId = selectedConnectionId
        this.runtimeSnapshot = runtimeSnapshot
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ConnectionViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_connection, parent, false)
        return ConnectionViewHolder(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: ConnectionViewHolder, position: Int) {
        holder.bind(items[position])
    }

    inner class ConnectionViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val cardView: MaterialCardView = view.findViewById(R.id.connectionCardView)
        private val statusDot: View = view.findViewById(R.id.connectionStatusDotView)
        private val nameTextView: TextView = view.findViewById(R.id.connectionNameTextView)
        private val endpointTextView: TextView = view.findViewById(R.id.connectionEndpointTextView)
        private val summaryTextView: TextView = view.findViewById(R.id.connectionSummaryTextView)

        fun bind(connection: SshConnectionProfile) {
            nameTextView.text = connection.name
            endpointTextView.text = connection.getEndpointLabel()
            val defaultSummary = itemView.context.getString(
                R.string.connection_summary,
                connection.groups.size,
                connection.groups.sumOf { it.ports.size },
            )
            val isCurrentConnection = runtimeSnapshot.connectionId == connection.id
            val isSelected = selectedConnectionId == connection.id
            val isActive = runtimeSnapshot.isActive && isCurrentConnection
            val isBusy = runtimeSnapshot.isConnecting && isCurrentConnection
            val isAttention = (runtimeSnapshot.isAwaitingAuthentication || runtimeSnapshot.isFaulted) && isCurrentConnection

            summaryTextView.text = if (isCurrentConnection) {
                runtimeSnapshot.statusText
            } else {
                defaultSummary
            }

            val statusColor = when {
                isActive -> R.color.connection_connected
                isAttention -> R.color.connection_attention
                isBusy -> R.color.connection_connecting
                else -> R.color.connection_disconnected
            }
            statusDot.setBackgroundResource(R.drawable.connection_status_dot)
            statusDot.background.setTint(itemView.context.getColor(statusColor))
            cardView.strokeWidth = if (isSelected) itemView.resources.getDimensionPixelSize(R.dimen.selected_stroke_width) else 0
            cardView.setOnClickListener { onConnectionSelected(connection) }
        }
    }
}
