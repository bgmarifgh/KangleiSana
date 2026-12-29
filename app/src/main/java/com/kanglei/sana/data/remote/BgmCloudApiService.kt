package com.kanglei.sana.data.remote

import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query

interface BgmCloudApiService {

    @POST("v1/auth/login")
    suspend fun login(@Body request: LoginRequest): AuthResponse

    @POST("v1/auth/secret-code")
    suspend fun loginWithSecretCode(@Body request: SecretCodeRequest): AuthResponse

    @POST("v1/auth/refresh")
    suspend fun refreshSession(@Body request: RefreshRequest): AuthResponse

    @POST("v1/auth/logout")
    suspend fun logout()

    @GET("v1/session/me")
    suspend fun getSessionStatus(): SessionStatusResponse

    @GET("v1/config/controls")
    suspend fun getControls(): BackendControlsDto

    @GET("v1/catalog/videos")
    suspend fun getCatalog(
        @Query("query") query: String? = null,
        @Query("bucket") bucket: String? = null,
        @Query("page") page: Int = 1,
        @Query("pageSize") pageSize: Int = 50
    ): CatalogResponse

    @POST("v1/videos/{videoId}/stream-url")
    suspend fun requestStreamUrl(@Path("videoId") videoId: String): StreamUrlResponse

    @POST("v1/videos/{videoId}/watched")
    suspend fun recordWatched(
        @Path("videoId") videoId: String,
        @Body request: WatchedUpdateRequest
    )

    @GET("v1/history/watched")
    suspend fun getWatchedHistory(): List<WatchedEntryDto>

    @POST("v1/videos/{videoId}/offline-authorize")
    suspend fun authorizeOfflineSave(
        @Path("videoId") videoId: String,
        @Body request: OfflineAuthorizeRequest
    ): OfflineAuthorizeResponse

    @POST("v1/ads/reward-verify")
    suspend fun verifyReward(@Body request: RewardVerifyRequest): RewardVerifyResponse

    @GET("v1/admin/overview")
    suspend fun getAdminOverview(): AdminOverviewResponse

    @PUT("v1/admin/controls")
    suspend fun updateControls(@Body controls: BackendControlsDto): BackendControlsDto

    @PATCH("v1/admin/videos/{videoId}/visibility")
    suspend fun updateVideoVisibility(
        @Path("videoId") videoId: String,
        @Body request: VisibilityUpdateRequest
    ): VideoItemDto

    @GET("v1/admin/users")
    suspend fun getAdminUsers(): List<AdminUserDto>

    @PATCH("v1/admin/users/{userId}/status")
    suspend fun updateUserStatus(
        @Path("userId") userId: String,
        @Body request: UserStatusUpdateRequest
    ): AdminUserDto

    @POST("v1/admin/sessions/{sessionId}/revoke")
    suspend fun revokeSession(@Path("sessionId") sessionId: String)
}
