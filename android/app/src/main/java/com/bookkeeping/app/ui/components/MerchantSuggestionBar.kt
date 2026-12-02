package com.bookkeeping.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bookkeeping.app.data.local.entity.TransactionCategory
import com.bookkeeping.app.data.merchant.MerchantCategorySuggestion
import com.bookkeeping.app.data.merchant.MerchantHistoryItem
import com.bookkeeping.app.data.merchant.MerchantHistorySuggest
import com.bookkeeping.app.data.merchant.MerchantIconCatalog
import com.bookkeeping.app.data.merchant.MerchantIconSpec
import com.bookkeeping.app.data.merchant.MerchantSuggestion
import com.bookkeeping.app.data.merchant.MergedSuggestion
import com.bookkeeping.app.data.repository.TransactionRepository
import com.bookkeeping.app.ui.theme.qingColors
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Real-time keyword suggestion strip backed by [MerchantIconCatalog].
 * Appears once the user types >= 1 character and hides after an exact match is picked.
 *
 * 数据源只有内置品牌目录，订阅页仍在用它。账本的三条录入路径（新建 / 编辑 / 待确认）用的是
 * 下面把「历史商户 + 内置品牌」合并的 [MerchantHistorySuggestions]。
 */
@Composable
fun MerchantSuggestionBar(
    query: String,
    onSelect: (MerchantSuggestion) -> Unit,
    modifier: Modifier = Modifier,
) {
    val suggestions = remember(query) {
        MerchantIconCatalog.suggestMerchants(query = query, limit = 5)
    }
    AnimatedVisibility(
        visible = suggestions.isNotEmpty(),
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier,
    ) {
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 2.dp),
        ) {
            items(suggestions, key = { it.displayName }) { item ->
                MerchantSuggestionChip(
                    suggestion = item,
                    onClick = { onSelect(item) },
                )
            }
        }
    }
}

/**
 * 历史商户 + 内置品牌合并后的联想条（纯渲染，数据由调用方给）。
 *
 * 历史项用浅强调底 + 「×N」次数标记，内置品牌项保持原来的品牌图标；没有品牌 spec 的历史
 * 商户只写名字，不为了对齐外观硬生成图标。
 */
@Composable
fun MerchantHistorySuggestionBar(
    query: String,
    suggestions: List<MergedSuggestion>,
    onSelect: (MergedSuggestion) -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = query.isNotBlank() && suggestions.isNotEmpty(),
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier,
    ) {
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 2.dp),
        ) {
            items(suggestions, key = { it.name.lowercase() }) { item ->
                MerchantHistoryChip(
                    item = item,
                    onClick = { onSelect(item) },
                )
            }
        }
    }
}

/**
 * 自取数据的商户联想条：进屏时一次性把历史商户（默认 200 条）读进内存，按键只在内存里过滤，
 * 不会每敲一个字就查一次数据库。
 *
 * 选中后：先按 [onPick] 填商户名，再异步查这个商户通常是什么分类并按 [onCategorySuggested]
 * 覆盖分类。用户要求「强制覆盖，但用户可以改」，所以这里不判断当前分类是不是默认值、也不弹
 * 确认；查不到分类就不回调，原分类保持不动。
 */
@Composable
fun MerchantHistorySuggestions(
    query: String,
    onPick: (MergedSuggestion) -> Unit,
    onCategorySuggested: (TransactionCategory) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val repository = remember(context.applicationContext) {
        merchantSuggestionRepository(context)
    }
    val history by produceState<List<MerchantHistoryItem>>(initialValue = emptyList(), repository) {
        value = if (repository == null) {
            emptyList()
        } else {
            withContext(Dispatchers.IO) {
                runCatching { repository.merchantUsage(200) }
                    .getOrDefault(emptyList())
                    .map { MerchantHistoryItem(it.merchant, it.useCount, it.lastUsedMs) }
            }
        }
    }
    val builtIn = remember(query) {
        MerchantIconCatalog.suggestMerchants(query = query, limit = 5).map { it.displayName }
    }
    val suggestions = remember(query, history, builtIn) {
        MerchantHistorySuggest.merge(
            history = MerchantHistorySuggest.filter(history, query, limit = 5),
            builtIn = builtIn,
            limit = 5,
        )
    }
    val scope = rememberCoroutineScope()
    // 选中后把这一条从候选里收起来：名字已经填进输入框，再留一个一模一样的 chip 会让人
    // 以为刚才那下没生效。用户继续改字（query 变了）就重新显示。
    var pickedName by remember { mutableStateOf<String?>(null) }
    MerchantHistorySuggestionBar(
        query = query,
        suggestions = if (pickedName == query) emptyList() else suggestions,
        onSelect = { picked ->
            pickedName = picked.name
            onPick(picked)
            if (repository != null) {
                scope.launch {
                    MerchantCategorySuggestion.categoryFor(picked.name, repository)
                        ?.let(onCategorySuggested)
                }
            }
        },
        modifier = modifier,
    )
}

@Composable
private fun MerchantSuggestionChip(
    suggestion: MerchantSuggestion,
    onClick: () -> Unit,
) {
    val colors = qingColors
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        color = colors.surfaceElevated,
    ) {
        Row(
            modifier = Modifier.padding(start = 6.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BrandGlyph(spec = suggestion.spec)
            Text(
                text = suggestion.displayName,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = colors.textPrimary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MerchantHistoryChip(
    item: MergedSuggestion,
    onClick: () -> Unit,
) {
    val colors = qingColors
    // 内置品牌沿用原来的图标；历史商户没有 spec，只显示名字与次数。
    val brand = remember(item.name, item.fromHistory) {
        if (item.fromHistory) null else MerchantIconCatalog.suggestionForName(item.name)
    }
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        color = if (item.fromHistory) colors.accentContainer else colors.surfaceElevated,
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (item.fromHistory) {
                Text(
                    text = "×${item.useCount}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.accentPrimary,
                    maxLines = 1,
                )
            } else if (brand != null) {
                BrandGlyph(spec = brand.spec)
            }
            Text(
                text = item.name,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = if (item.fromHistory) colors.accentPrimary else colors.textPrimary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 品牌图标块：有本地 logo 用 logo，有系统图标用系统图标，都没有就用首字缩写。 */
@Composable
private fun BrandGlyph(spec: MerchantIconSpec) {
    val brandColor = Color(spec.colorArgb)
    val brandDrawable = remember(spec.key) {
        brandLogoDrawableRes(spec.key)
    }
    val vector = remember(spec.systemIcon) {
        merchantSystemIcon(spec.systemIcon)
    }
    Box(
        modifier = Modifier
            .size(20.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(brandColor.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
    ) {
        if (brandDrawable != null) {
            androidx.compose.foundation.Image(
                painter = androidx.compose.ui.res.painterResource(id = brandDrawable),
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.size(20.dp),
            )
        } else if (vector != null) {
            Icon(
                imageVector = vector,
                contentDescription = null,
                tint = brandColor,
                modifier = Modifier.size(13.dp),
            )
        } else {
            Text(
                text = spec.initials,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = brandColor,
            )
        }
    }
}

/**
 * Hilt 接出：新建 / 编辑 / 待确认三个入口都是不带 Hilt 依赖的纯 UI 组件，为了两条只读查询把
 * Repository 一路透传四五层不值得，这里直接取应用级单例。取不到（预览环境等）时返回 null，
 * 联想条降级成只显示内置品牌。
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface MerchantSuggestionEntryPoint {
    fun transactionRepository(): TransactionRepository
}

private fun merchantSuggestionRepository(context: android.content.Context): TransactionRepository? =
    runCatching {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            MerchantSuggestionEntryPoint::class.java,
        ).transactionRepository()
    }.getOrNull()
