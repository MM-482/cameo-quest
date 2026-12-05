package dev.pov.tv

/**
 * Pictures a profile can wear in place of its initials, as tvOS shows an account photo: an animal from the
 * TV's own emoji font on a soft two-tone sphere.
 */
internal object CameoProfilePictures {
    data class Picture(val key: String, val glyph: String, val name: String, val top: Int, val bottom: Int)

    val all = listOf(
        Picture("fox", "🦊", "Fox", 0xFFFFB27A.toInt(), 0xFFE2652F.toInt()),
        Picture("panda", "🐼", "Panda", 0xFFB9F0D8.toInt(), 0xFF4FA88A.toInt()),
        Picture("tiger", "🐯", "Tiger", 0xFFFFD98A.toInt(), 0xFFD9902A.toInt()),
        Picture("frog", "🐸", "Frog", 0xFFC9F29B.toInt(), 0xFF5D9F3A.toInt()),
        Picture("octopus", "🐙", "Octopus", 0xFFFFB8D2.toInt(), 0xFFD0527F.toInt()),
        Picture("unicorn", "🦄", "Unicorn", 0xFFD9C6FF.toInt(), 0xFF8A63D2.toInt()),
        Picture("dog", "🐶", "Dog", 0xFFA9D8FF.toInt(), 0xFF3F86C9.toInt()),
        Picture("cat", "🐱", "Cat", 0xFFFFD0C2.toInt(), 0xFFD9775C.toInt()),
        Picture("lion", "🦁", "Lion", 0xFFFFE6A3.toInt(), 0xFFC7941F.toInt()),
        Picture("penguin", "🐧", "Penguin", 0xFFC8E8FF.toInt(), 0xFF4B7FB0.toInt()),
        Picture("koala", "🐨", "Koala", 0xFFD4DCE6.toInt(), 0xFF6F7F92.toInt()),
        Picture("monkey", "🐵", "Monkey", 0xFFF2D7B0.toInt(), 0xFFA9784A.toInt()),
    )

    fun find(key: String?): Picture? = all.firstOrNull { it.key == key }
}
