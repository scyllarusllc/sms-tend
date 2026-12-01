package com.example.smstend

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams

/**
 * SMS Tend Pro: a Google Play subscription (product `pro_monthly`, US$1.99 a month, 7-day free trial set up as an offer
 * in Play Console). Pro unlocks live sync, website replies, website reads applied to the phone, and names added to the
 * phone's contacts. The SMS app itself, "Sync all SMS" and forwarding new SMS stay free.
 *
 * The answer is cached in preferences and refreshed from Google Play when the app opens and every 15 minutes
 * (ReadSyncJob). Debug builds count as Pro, so development needs no purchase, and so does a phone synced with the
 * demo website (SyncSettings.demoVerified), so Google Play's reviewers can try every feature.
 */
object Pro {
    private const val TAG = "SmsTend"
    private val PRODUCT = BuildConfig.PRO_PRODUCT_ID

    private fun prefs(context: Context) = context.getSharedPreferences("pro", Context.MODE_PRIVATE)

    fun isActive(context: Context): Boolean =
        BuildConfig.DEBUG || prefs(context).getBoolean("active", false) || SyncSettings(context).demoVerified

    private var client: BillingClient? = null

    /** The open screen, told when Pro starts or ends (for example right after a purchase), on a billing thread. */
    var listener: ((Boolean) -> Unit)? = null

    private fun client(context: Context): BillingClient = client ?: BillingClient.newBuilder(context.applicationContext)
        .setListener { result, purchases ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) handle(context.applicationContext, purchases.orEmpty())
        }
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .enableAutoServiceReconnection()
        .build().also { client = it }

    private fun connected(context: Context, then: (BillingClient?) -> Unit) {
        val c = client(context)
        if (c.isReady) { then(c); return }
        c.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) =
                then(if (result.responseCode == BillingClient.BillingResponseCode.OK) c else null)
            override fun onBillingServiceDisconnected() {}
        })
    }

    /** Asks Google Play whether the subscription is active; `done(active)` runs on a billing thread. */
    fun refresh(context: Context, done: ((Boolean) -> Unit)? = null) {
        connected(context) { c ->
            if (c == null) { done?.invoke(isActive(context)); return@connected }
            c.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()) { result, purchases ->
                if (result.responseCode == BillingClient.BillingResponseCode.OK) handle(context.applicationContext, purchases, replace = true)
                done?.invoke(isActive(context))
            }
        }
    }

    /** Records active purchases (acknowledging new ones, which Google requires within 3 days). */
    private fun handle(context: Context, purchases: List<Purchase>, replace: Boolean = false) {
        val active = purchases.any { PRODUCT in it.products && it.purchaseState == Purchase.PurchaseState.PURCHASED }
        if (active || replace) {
            val was = prefs(context).getBoolean("active", false)
            prefs(context).edit().putBoolean("active", active).apply()
            if (was != active) { SyncService.apply(context); listener?.invoke(active) }   // live sync, and the open screen
        }
        report(context, purchases)
        for (p in purchases) {
            if (p.purchaseState == Purchase.PurchaseState.PURCHASED && !p.isAcknowledged) {
                client?.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(p.purchaseToken).build()) { r ->
                    if (r.responseCode != BillingClient.BillingResponseCode.OK) Log.w(TAG, "Acknowledge failed: ${r.debugMessage}")
                }
            }
        }
    }

    /** smstend.com decides Pro itself (it asks Google Play): send it the subscription when it is new or changed, and
     *  again twice a day so renewals reach it. Only while signed in there with Google. */
    private fun report(context: Context, purchases: List<Purchase>) {
        val settings = SyncSettings(context)
        if (!settings.hosted) return
        val purchase = purchases.firstOrNull { PRODUCT in it.products && it.purchaseState == Purchase.PurchaseState.PURCHASED } ?: return
        val prefs = prefs(context)
        val now = System.currentTimeMillis()
        if (prefs.getString("reported", "") == purchase.purchaseToken && now - prefs.getLong("reportedAt", 0) < 12 * 3600_000L) return
        Thread {
            runCatching { SyncClient(settings).reportPro(purchase.purchaseToken) }
                .onSuccess { pro ->
                    prefs.edit().putString("reported", purchase.purchaseToken).putLong("reportedAt", now).apply()
                    if (pro) { SyncService.apply(context); FullSync.runIfDue(context) }   // Pro just reached smstend.com
                }
                .onFailure { Log.w(TAG, "Could not report Pro to ${settings.serverUrl}", it) }
        }.start()
    }

    /** After signing in to smstend.com (maybe another account): report the subscription again on the next refresh. */
    fun forgetReport(context: Context) = prefs(context).edit().remove("reported").remove("reportedAt").apply()

    /** The product with its offers, or null when Play cannot show it (no Play Store, not published yet). */
    fun loadProduct(context: Context, done: (ProductDetails?) -> Unit) {
        connected(context) { c ->
            if (c == null) { done(null); return@connected }
            val params = QueryProductDetailsParams.newBuilder().setProductList(listOf(
                QueryProductDetailsParams.Product.newBuilder().setProductId(PRODUCT).setProductType(BillingClient.ProductType.SUBS).build())).build()
            c.queryProductDetailsAsync(params) { _, result -> done(result.productDetailsList.firstOrNull()) }
        }
    }

    /** "US$1.99/month, 7 days free" from Play's own prices (in the buyer's currency), or null. */
    fun describe(details: ProductDetails): String? {
        val offer = bestOffer(details) ?: return null
        val phases = offer.pricingPhases.pricingPhaseList
        val paid = phases.lastOrNull { it.priceAmountMicros > 0 } ?: return null
        val trial = phases.firstOrNull { it.priceAmountMicros == 0L }
        val per = if (paid.billingPeriod == "P1M") "month" else paid.billingPeriod
        val trialText = trial?.billingPeriod?.let { p -> Regex("P(\\d+)([DWM])").find(p)?.let { m ->
            val (n, unit) = m.destructured
            " · ${if (unit == "W") n.toInt() * 7 else n} ${if (unit == "M") "month" else "day"}${if (n == "1" && unit != "W") "" else "s"} free"
        } }.orEmpty()
        return "${paid.formattedPrice}/$per$trialText"
    }

    /** The free-trial offer when the buyer is still eligible (Play only returns offers they can use), else the base plan. */
    private fun bestOffer(details: ProductDetails) = details.subscriptionOfferDetails?.let { offers ->
        offers.firstOrNull { o -> o.pricingPhases.pricingPhaseList.any { it.priceAmountMicros == 0L } } ?: offers.firstOrNull()
    }

    fun buy(activity: Activity, details: ProductDetails): Boolean {
        val offer = bestOffer(details) ?: return false
        val params = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(
            BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(details).setOfferToken(offer.offerToken).build())).build()
        return client(activity).launchBillingFlow(activity, params).responseCode == BillingClient.BillingResponseCode.OK
    }

    /** Google Play's page to cancel or change the subscription. */
    fun manage(activity: Activity) = activity.startActivity(Intent(Intent.ACTION_VIEW,
        Uri.parse("https://play.google.com/store/account/subscriptions?sku=$PRODUCT&package=${activity.packageName}")))
}
