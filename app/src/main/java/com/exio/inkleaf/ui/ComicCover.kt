package com.exio.inkleaf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import coil.compose.AsyncImage
import com.exio.inkleaf.R
import com.exio.inkleaf.data.CoverCrop
import com.exio.inkleaf.plugin.PageImage
import java.io.File

/** 书名由相邻文字提供。在线封面保留源要求的请求头和缓存键。 */
@Composable
internal fun ComicCover(cover: PageImage?, modifier: Modifier, crop: CoverCrop = CoverCrop.CROP) {
    val context = LocalContext.current
    val request = remember(cover, context) { cover?.toImageRequest(context) }
    CoverImage(request, modifier, crop)
}

@Composable
internal fun LocalComicCover(
    path: String?,
    modifier: Modifier,
    crop: CoverCrop = CoverCrop.CROP,
    fallbackPath: String? = null,
) {
    // 让 Coil 在后台处理文件缺失、失效和解码错误。
    val file = remember(path) { path?.takeIf(String::isNotBlank)?.let(::File) }
    val fallback = remember(fallbackPath) { fallbackPath?.takeIf(String::isNotBlank)?.let(::File) }
    CoverImage(file, modifier, crop, fallback)
}

@Composable
private fun CoverImage(model: Any?, modifier: Modifier, crop: CoverCrop, fallback: File? = null) {
    var current by remember(model, fallback) { mutableStateOf(model ?: fallback) }
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (current == null) {
            Icon(
                painterResource(R.drawable.ic_image),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            AsyncImage(
                model = current,
                contentDescription = null,
                contentScale = if (crop == CoverCrop.CONTAIN) ContentScale.Fit else ContentScale.Crop,
                alignment = if (crop == CoverCrop.TOP_CROP) Alignment.TopCenter else Alignment.Center,
                onError = { current = fallback?.takeUnless { it == current } },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
