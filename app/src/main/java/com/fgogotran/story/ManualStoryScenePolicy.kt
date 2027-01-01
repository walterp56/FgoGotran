package com.fgogotran.story

/** Manual tap routing only. Continue-diamond owns dialogue; otherwise choices only. */
internal object ManualStoryScenePolicy {
    enum class Route { DIALOGUE, CHOICES }

    fun select(hasDiamond: Boolean): Route =
        if (hasDiamond) Route.DIALOGUE else Route.CHOICES

    /** A manual scene owns either dialogue (with optional speaker name) or choices, never both. */
    fun isExclusiveContent(hasName: Boolean, hasDialogue: Boolean, hasChoices: Boolean): Boolean =
        (hasDialogue && !hasChoices) || (hasChoices && !hasDialogue && !hasName)
}
