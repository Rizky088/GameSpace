/*
 * Copyright (C) 2026 Rizky088 & IRedDragonICY
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.axion.compose.lifecycle

import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private class ViewAttachedLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    fun onAttach() {
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun onDetach() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
    }
}

/**
 * Attaches a Compose-compatible LifecycleOwner + SavedStateRegistryOwner to an
 * overlay View for as long as it is attached to a WindowManager window.
 */
fun View.repeatWhenAttached(block: suspend LifecycleOwner.() -> Unit) {
    var owner: ViewAttachedLifecycleOwner? = null
    var job: Job? = null

    fun attach() {
        if (owner != null) return
        val newOwner = ViewAttachedLifecycleOwner()
        setViewTreeLifecycleOwner(newOwner)
        setViewTreeSavedStateRegistryOwner(newOwner)
        newOwner.onAttach()
        owner = newOwner
        job = newOwner.lifecycleScope.launch(Dispatchers.Main.immediate) {
            newOwner.block()
        }
    }

    fun detach() {
        job?.cancel()
        job = null
        owner?.onDetach()
        owner = null
    }

    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = attach()
        override fun onViewDetachedFromWindow(v: View) = detach()
    })

    if (isAttachedToWindow) {
        attach()
    }
}
