package com.fabrimena.wakeywakey.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.fabrimena.wakeywakey.AppContainer
import com.fabrimena.wakeywakey.WakeyApp

/**
 * Crea (o recupera) un ViewModel con acceso al [AppContainer]. El ViewModel queda ligado al
 * destino de navegación actual, así que se destruye cuando la pantalla sale de la pila.
 */
@Composable
inline fun <reified VM : ViewModel> appViewModel(crossinline create: (AppContainer) -> VM): VM {
    val container = (LocalContext.current.applicationContext as WakeyApp).container
    return viewModel(factory = viewModelFactory { initializer { create(container) } })
}

/** Igual que [appViewModel], para ViewModels que leen los argumentos de navegación. */
@Composable
inline fun <reified VM : ViewModel> appViewModelWithState(
    crossinline create: (AppContainer, SavedStateHandle) -> VM,
): VM {
    val container = (LocalContext.current.applicationContext as WakeyApp).container
    return viewModel(factory = viewModelFactory { initializer { create(container, createSavedStateHandle()) } })
}
