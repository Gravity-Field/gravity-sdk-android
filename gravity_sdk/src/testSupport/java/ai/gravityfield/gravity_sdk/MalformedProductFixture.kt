package ai.gravityfield.gravity_sdk

internal object MalformedProductFixture {
    fun slot(index: Int, endpoint: String = "http://127.0.0.1") = mapOf<String, Any?>(
        "item" to mapOf("label" to "Product $index"), "fallback" to false,
        "strId" to index, "slotId" to "s$index",
        "events" to listOf(
            mapOf("type" to "visible_impression", "urls" to listOf("$endpoint/product-visible-$index")),
            mapOf("type" to "click", "urls" to listOf("$endpoint/product-click-$index")),
        ),
    )
    fun products(slots: Any?) = mapOf("strategyId" to "strategy", "fallback" to false, "slots" to slots)
    fun content(slots: Any?, container: String = "row") = mapOf<String, Any?>(
        "contentId" to "products", "contentType" to "native", "deliveryMethod" to "modal",
        "variables" to mapOf("elements" to listOf(
            mapOf("type" to "text", "text" to "Before"),
            mapOf("type" to "products-container", "style" to mapOf(
                "productContainerType" to container, "size" to mapOf("height" to 140),
                "gridSettings" to mapOf("columns" to 2),
            )),
            mapOf("type" to "text", "text" to "After"),
        )),
        "products" to products(slots),
    )
    fun response(slots: Any?, container: String = "row", selector: String = "a") = mapOf("data" to listOf(
        mapOf("selector" to selector, "payload" to listOf(mapOf(
            "campaignId" to "campaign", "experienceId" to "e", "variationId" to "v", "decisionId" to "d",
            "contents" to listOf(content(slots, container)),
        ))),
    ))
}
