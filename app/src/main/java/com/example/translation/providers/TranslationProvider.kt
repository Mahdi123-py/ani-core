package com.example.translation.providers

import com.example.translation.model.ProviderExecutionSnapshot
import com.example.translation.model.ProviderTestResult
import com.example.translation.model.TranslationRequest
import com.example.translation.model.TranslationResult

interface TranslationProvider {
    val id: String
    val displayName: String

    fun isConfigured(): Boolean
    suspend fun translate(request: TranslationRequest): TranslationResult
    suspend fun testConnection(): ProviderTestResult

    suspend fun translate(
        request: TranslationRequest,
        snapshot: ProviderExecutionSnapshot
    ): TranslationResult

    suspend fun testConnection(
        snapshot: ProviderExecutionSnapshot
    ): ProviderTestResult
}
