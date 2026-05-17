package com.vkpdeveloper.ftw.ui.compose.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/**
 * Mirrors moneyLogLayout in activity_main.xml. Used both for "log spend"
 * (when a money transaction was detected) and "select directory" prompts.
 */
@Immutable
data class MoneyLogDialogState(
    val title: String,
    val detected: String,
    val showFormFields: Boolean,
    val initialAmount: String,
    val initialCategory: String,
    val initialAccount: String,
    val actionLabel: String,
    val onCategoryClick: () -> Unit,
    val onAction: (amount: String, category: String, account: String, remark: String) -> Unit,
)

@Composable
fun MoneyLogDialog(state: MoneyLogDialogState) {
    var amount by remember(state) { mutableStateOf(state.initialAmount) }
    var account by remember(state) { mutableStateOf(state.initialAccount) }
    var remark by remember(state) { mutableStateOf("") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.dialogShade)
            .pointerInput(Unit) { /* swallow */ }
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .shadow(elevation = 8.dp, shape = RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(FtwTheme.colors.primaryInverse)
                .padding(start = 24.dp, end = 16.dp, top = 24.dp, bottom = 24.dp),
        ) {
            FtwText(
                text = state.title,
                style = FtwTheme.typography.textLarge,
                color = FtwTheme.colors.primary,
            )

            Spacer(modifier = Modifier.height(20.dp))
            FtwText(
                text = state.detected,
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primary,
                modifier = Modifier.fillMaxWidth(),
            )

            if (state.showFormFields) {
                Spacer(modifier = Modifier.height(20.dp))
                Label("Amount")
                OutlinedTextField(
                    value = amount,
                    onValueChange = { amount = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )

                Spacer(modifier = Modifier.height(16.dp))
                Label("Category")
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { state.onCategoryClick() }
                        .padding(vertical = 8.dp),
                ) {
                    FtwText(
                        text = state.initialCategory,
                        style = FtwTheme.typography.textSmall,
                        color = FtwTheme.colors.primary,
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))
                Label("Bank account")
                OutlinedTextField(
                    value = account,
                    onValueChange = { account = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(modifier = Modifier.height(16.dp))
                Label("Remark")
                OutlinedTextField(
                    value = remark,
                    onValueChange = { remark = it },
                    singleLine = true,
                    placeholder = { FtwText("Optional", style = FtwTheme.typography.textSmall, alpha = 0.5f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(modifier = Modifier.height(20.dp))
            Box(
                modifier = Modifier
                    .align(Alignment.End)
                    .clip(RoundedCornerShape(4.dp))
                    .clickable {
                        state.onAction(amount, state.initialCategory, account, remark)
                    }
                    .padding(8.dp),
            ) {
                FtwText(
                    text = state.actionLabel,
                    style = FtwTheme.typography.textSmallBold.copy(fontSize = 18.sp),
                    color = FtwTheme.colors.primary,
                )
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    FtwText(
        text = text,
        style = FtwTheme.typography.textSmallBold,
        color = FtwTheme.colors.primary,
    )
}
