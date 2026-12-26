package com.chumpautomation.forgepal.forge.network

import com.chumpautomation.forgepal.forge.model.ForgeGateState
import com.chumpautomation.forgepal.forge.model.ForgeProvider
import java.io.IOException
import okhttp3.Interceptor
import okhttp3.Response

class AirGapBoundaryInterceptor(
    private val stateProvider: () -> ForgeGateState,
    private val requiredDisclaimerVersion: Int = 1
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val state = stateProvider()
        if (
            !state.isEnabled ||
            state.disclaimerAcceptedVersion < requiredDisclaimerVersion ||
            state.activeProvider == ForgeProvider.LOCAL_ONLY
        ) {
            throw IOException("AIR_GAP_BLOCKED: Forge cloud access is disabled.")
        }
        return chain.proceed(chain.request())
    }
}
