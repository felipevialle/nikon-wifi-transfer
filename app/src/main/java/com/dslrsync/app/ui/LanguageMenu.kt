package com.dslrsync.app.ui

import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.core.os.LocaleListCompat
import com.dslrsync.app.R

private enum class AppLanguage(val tag: String, @StringRes val label: Int) {
    SYSTEM("", R.string.language_system),
    ENGLISH("en", R.string.language_en),
    PORTUGUESE_BR("pt-BR", R.string.language_pt_br),
}

/**
 * Translate icon that opens the language menu. The choice is applied through AppCompat's per-app
 * language API: it is saved, recreates the activity and shows up in the Android 13+ settings.
 */
@Composable
fun LanguageMenuButton() {
    var open by remember { mutableStateOf(false) }
    val current = AppCompatDelegate.getApplicationLocales().toLanguageTags()
    Box {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_translate), contentDescription = stringResource(R.string.language))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            AppLanguage.entries.forEach { language ->
                DropdownMenuItem(
                    text = { Text(stringResource(language.label)) },
                    onClick = {
                        open = false
                        if (language.tag != current) {
                            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(language.tag))
                        }
                    },
                    trailingIcon = {
                        if (language.tag == current) Icon(Icons.Filled.Check, contentDescription = null)
                    },
                )
            }
        }
    }
}
