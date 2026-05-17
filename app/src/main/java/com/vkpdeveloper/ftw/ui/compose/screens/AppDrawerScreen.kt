package com.vkpdeveloper.ftw.ui.compose.screens

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.recyclerview.widget.RecyclerView
import com.vkpdeveloper.ftw.databinding.FragmentAppDrawerBinding
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

/**
 * App drawer screen. Compose hosts the layout and background; the
 * RecyclerView + AppDrawerAdapter (search results, ranker, contacts,
 * clipboard, etc.) is reused via AndroidView. The whole legacy XML is
 * inflated as one piece because the search bar, tip text and list need
 * to stay positioned exactly as before.
 *
 * The fragment owns adapter setup and click wiring; this composable is
 * just the visual host.
 */
@Composable
fun AppDrawerScreen(
    onBindView: (FragmentAppDrawerBinding) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val binding = FragmentAppDrawerBinding.inflate(LayoutInflater.from(ctx))
                onBindView(binding)
                binding.root
            },
        )
    }
}
