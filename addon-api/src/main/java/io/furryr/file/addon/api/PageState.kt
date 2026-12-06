package io.furryr.file.addon.api

/**
 * Marker base for a page's durable, non-view state.
 *
 * Subclasses carry their own fields; this base deliberately has no shared
 * data. RendererBase exposes the concrete state, never the private session.
 */
abstract class PageState : java.io.Serializable
