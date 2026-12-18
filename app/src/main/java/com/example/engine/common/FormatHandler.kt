package com.example.engine.common

import java.io.File

/**
 * Modular FormatHandler abstraction as specified in DocBox architecture.
 * Each document format implements open -> render -> edit -> save cleanly.
 */
interface FormatHandler<TState, TAction> {
    suspend fun open(sourceFile: File, displayName: String): Result<TState>
    fun render(state: TState): String
    fun edit(state: TState, action: TAction): TState
    suspend fun save(state: TState, tempOutFile: File): Result<Unit>
}
