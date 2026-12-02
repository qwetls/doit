package com.xeylabs.doit.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.xeylabs.doit.ui.theme.GlassBorder
import com.xeylabs.doit.ui.theme.GlassFill
import com.xeylabs.doit.ui.theme.GlassHighlight

fun Modifier.glassBackground(shape: Shape = RoundedCornerShape(16.dp)): Modifier {
    return this
        .clip(shape)
        .background(
            brush = Brush.verticalGradient(listOf(GlassHighlight, GlassFill)),
            shape = shape
        )
        .border(1.dp, GlassBorder, shape)
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    Card(
        modifier = modifier
            .fillMaxWidth()
            .shadow(6.dp, shape),
        shape = shape,
        border = BorderStroke(1.dp, GlassBorder),
        colors = CardDefaults.cardColors(containerColor = GlassFill),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        content = {
            Column(
                modifier = Modifier
                    .background(
                        brush = Brush.verticalGradient(listOf(GlassHighlight, GlassFill)),
                        shape = shape
                    )
                    .padding(16.dp),
                content = content
            )
        }
    )
}
