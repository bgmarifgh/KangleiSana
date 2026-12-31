package com.kanglei.sana.data.remote

import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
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

    @GET("v1/public/config")
    suspend fun getPublicConfig(): PublicConfigResponse

    @POST("v1/auth/register")
    suspend fun register(@Body request: RegisterRequest): RegisterResponse

    @POST("v1/free-access/batches")
    suspend fun createFreeAccessBatch(@Body request: CreateBatchRequest): TicketBatchDto

    @POST("v1/free-access/batches/{batchId}/complete-ad")
    suspend fun completeFreeAccessAd(
        @Path("batchId") batchId: String,
        @Body request: CompleteAdRequest
    ): CompleteAdResponse

    @POST("v1/free-access/tickets/earn")
    suspend fun earnFreeAccessTicket(@Body request: EarnTicketRequest): EarnTicketResponse

    @POST("v1/free-access/tickets/redeem-available")
    suspend fun redeemAvailableTickets(@Body request: RedeemAvailableTicketsRequest): RedeemAvailableTicketsResponse

    @POST("v1/free-access/tickets/redeem")
    suspend fun redeemFreeAccessTicket(@Body request: RedeemTicketRequest): RedeemTicketResponse

    @GET("v1/tickets/me")
    suspend fun getMyTickets(
        @Header("X-Device-Id") deviceId: String
    ): TicketsMeResponse

    @GET("v1/version/check")
    suspend fun checkVersion(): VersionCheckResponse

    @POST("v1/analytics/streaming")
    suspend fun submitStreamingAnalytics(@Body request: StreamingAnalyticsBatchRequest): StreamingAnalyticsIngestResponse

    @GET("v1/admin/analytics/streaming")
    suspend fun getAdminStreamingAnalytics(
        @Query("windowHours") windowHours: Int = 24
    ): StreamingAnalyticsSummaryDto

    @GET("v1/admin/version-policy")
    suspend fun getAdminVersionPolicy(): AdminVersionPolicyResponse

    @PUT("v1/admin/version-policy")
    suspend fun updateAdminVersionPolicy(@Body request: UpdateVersionPolicyRequest): AdminVersionPolicyResponse

    @POST("v1/admin/version-policy/blocked")
    suspend fun blockVersion(@Body request: BlockVersionRequest): AdminVersionPolicyResponse

    @DELETE("v1/admin/version-policy/blocked/{version}")
    suspend fun unblockVersion(@Path("version") version: String): AdminVersionPolicyResponse
}
