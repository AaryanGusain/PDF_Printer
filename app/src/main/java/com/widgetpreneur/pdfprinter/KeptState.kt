package com.widgetpreneur.pdfprinter

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable

/**
 * A choice that stays when the phone is turned. Android stores it by its name and not as an object, because the
 * class behind an object can have another name after an update of the app.
 */
@Composable
internal inline fun <reified T : Enum<T>> rememberChoice(first: T, vararg keys: Any?): MutableState<T> =
    rememberSaveable(*keys, stateSaver = Saver<T, String>({ it.name }, { name -> enumValues<T>().firstOrNull { it.name == name } })) {
        mutableStateOf(first)
    }

/** The files that were picked in a list, in the order in which they were picked. They stay when the phone is turned. */
@Composable
internal fun rememberPicked(): MutableState<Set<String>> =
    rememberSaveable(stateSaver = listSaver<Set<String>, String>({ it.toList() }, { it.toSet() })) { mutableStateOf(emptySet()) }
