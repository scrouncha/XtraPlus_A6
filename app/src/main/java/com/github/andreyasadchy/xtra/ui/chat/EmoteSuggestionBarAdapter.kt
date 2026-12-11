package com.github.andreyasadchy.xtra.ui.chat

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil3.imageLoader
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.target
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.model.chat.Emote
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs

/**
 * Horizontal suggestion bar adapter displayed above the mobile chat input box
 * when typing emote names (without requiring a leading ':').
 */
class EmoteSuggestionBarAdapter(
    private val context: Context,
    private val onEmoteClick: (Emote) -> Unit,
) : RecyclerView.Adapter<EmoteSuggestionBarAdapter.ViewHolder>() {

    private var items: List<Emote> = emptyList()
    private val imageLibrary = context.prefs().getString(C.CHAT_IMAGE_LIBRARY, "0")
    private val emoteQuality = context.prefs().getString(C.CHAT_IMAGE_QUALITY, "4") ?: "4"

    fun submitList(newItems: List<Emote>) {
        if (items.size == newItems.size && items.indices.all { items[it].name == newItems[it].name }) {
            return
        }
        items = newItems
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_emote_suggestion_chip, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val emote = items.getOrNull(position) ?: return
        holder.name.text = emote.name.orEmpty()
        holder.image.setImageDrawable(null)
        val url = when (emoteQuality) {
            "4" -> emote.url4x ?: emote.url3x ?: emote.url2x ?: emote.url1x
            "3" -> emote.url3x ?: emote.url2x ?: emote.url1x
            "2" -> emote.url2x ?: emote.url1x
            else -> emote.url1x
        }
        if (!url.isNullOrBlank()) {
            if (imageLibrary == "0" || (imageLibrary == "1" && !emote.format.equals("webp", true))) {
                context.imageLoader.enqueue(
                    ImageRequest.Builder(context).apply {
                        data(url)
                        if (emote.thirdParty) {
                            httpHeaders(
                                NetworkHeaders.Builder()
                                    .add("User-Agent", "Xtra/" + BuildConfig.VERSION_NAME)
                                    .build()
                            )
                        }
                        crossfade(true)
                        target(holder.image)
                    }.build()
                )
            } else {
                Glide.with(holder.image)
                    .load(
                        if (emote.thirdParty) {
                            GlideUrl(url) { mapOf("User-Agent" to "Xtra/" + BuildConfig.VERSION_NAME) }
                        } else {
                            url
                        }
                    )
                    .diskCacheStrategy(DiskCacheStrategy.DATA)
                    .transition(DrawableTransitionOptions.withCrossFade())
                    .into(holder.image)
            }
        }
        holder.itemView.setOnClickListener { onEmoteClick(emote) }
    }

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val image: ImageView = view.findViewById(R.id.emoteImage)
        val name: TextView = view.findViewById(R.id.emoteName)
    }
}
