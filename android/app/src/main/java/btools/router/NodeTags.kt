package btools.router

// MessageData has package visibility. Read the incoming edge's endpoint without
// exposing the mutable engine message or changing the pinned routing library.
internal fun OsmPathElement.endpointTags(): String? = message?.nodeKeyValues
