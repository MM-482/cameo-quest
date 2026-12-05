package dev.pov.tv

import android.content.Context
import dev.pov.tv.data.CatalogApi
import dev.pov.tv.data.CatalogCredit
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.Net
import org.json.JSONObject
import java.util.Locale

internal data class CameoPersonCredit(
    val id: String,
    val name: String,
    val role: String,
    val portrait: CameoPortrait? = null,
    val character: String = "",
    val portraitFile: String? = null,
)

/**
 * Public person relations by exact Wikidata entity ID. Requests go through [CameoFilmDatabase], which keeps to the
 * service's limits, and answers are remembered in [remembered] so they are asked for once.
 */
internal class CameoCreditsApi(
    private val catalog: CatalogApi,
    private val remembered: CameoPeopleCache? = null,
    private val photos: CameoCommonsPortraits = CameoCommonsPortraits.shared,
    private val get: (String) -> JSONObject = { address -> CameoFilmDatabase.fetch(address) },
) {
    constructor(context: Context, catalog: CatalogApi = CatalogApi(context)) : this(catalog, CameoPeopleCache.of(context))

    fun credits(item: MediaItemData): List<CameoPersonCredit> {
        require(item.type in setOf("movie", "series") && IMDB.matches(item.imdbId))
        val billed = runCatching { catalog.billedCredits(item) }.getOrDefault(emptyList())
        val verified = verifiedCredits(item)
        if (billed.isNotEmpty()) return mergeBilling(billed, verified)
        if (verified.isNotEmpty()) return verified
        return catalog.creditNames(item).map { (role, name) -> CameoPersonCredit("", name, role) }
    }

    /** Preserve provider billing. A unique public entry adds filmography and a credited Commons portrait fallback. */
    private fun mergeBilling(
        billed: List<CatalogCredit>,
        verified: List<CameoPersonCredit>,
    ): List<CameoPersonCredit> {
        val byNameAndRole = verified.groupBy { it.role to plain(it.name) }
        val billingKeys = billed.mapTo(mutableSetOf()) { it.role to plain(it.name) }
        val listed = billed.map { credit ->
            val match = byNameAndRole[credit.role to plain(credit.name)]?.singleOrNull()
            val portrait = CameoTmdbPortraits.create(credit.name, credit.portraitPath, credit.tmdbPersonId)
            match?.copy(name = credit.name, portrait = portrait ?: match.portrait,
                character = credit.character.ifBlank { match.character })
                ?: CameoPersonCredit("", credit.name, credit.role, portrait = portrait, character = credit.character)
        }
        val additional = verified.filterNot { (it.role to plain(it.name)) in billingKeys }
        return (listed + additional).sortedBy { it.role != "director" }
    }

    private fun verifiedCredits(item: MediaItemData): List<CameoPersonCredit> {
        val key = "credits:${item.type}:${item.imdbId}"
        remembered?.people(key)?.let { saved ->
            return withPortraits(saved).also { if (it != saved) remembered.putPeople(key, it) }
        }
        val verified = runCatching {
            val works = entities(query("haswbstatement:P345=${item.imdbId}", 6))
                .filter { item.imdbId in strings(it, "P345") }
            val work = works.singleOrNull() ?: return@runCatching emptyList()
            // Directors and cast together fit one request for their entries (25 at a time).
            val directors = linked(work, "P57").take(4)
            val cast = linked(work, "P161").take(25 - directors.size)
            val people = entities(directors + cast).associateBy { it.optString("id") }
            (directors.map { it to "director" } + cast.map { it to "cast" }).distinct().mapNotNull { (id, role) ->
                people[id]?.let { person(it, role) }
            }
        }.getOrDefault(emptyList())
        if (verified.isNotEmpty()) {
            return withPortraits(verified).also { remembered?.putPeople(key, it) }
        }
        return emptyList()
    }

    /** Only an unambiguous, role-compatible exact public label can open a related discovery query. */
    fun findPerson(name: String, role: String): CameoPersonCredit? {
        val term = name.trim().takeIf { it.length in 2..80 && it.none(Char::isISOControl) } ?: return null
        val occupations = when (role) {
            "cast" -> CAST_JOBS
            "director" -> DIRECTOR_JOBS
            else -> return null
        }
        val request = "$API?action=wbsearchentities&format=json&language=en&limit=20&search=${Net.encode(term)}"
        val matches = get(request).optJSONArray("search") ?: return null
        val ids = (0 until minOf(matches.length(), 20)).mapNotNull { index ->
            val item = matches.optJSONObject(index) ?: return@mapNotNull null
            item.optString("id").takeIf { ENTITY.matches(it) && sameName(item.optString("label"), term) }
        }
        val exact = entities(ids).filter { sameName(label(it), term) && "Q5" in linked(it, "P31") }
        val single = exact.singleOrNull() ?: return null
        if (linked(single, "P106").none { it in occupations }) return null
        return person(single, role)
    }

    /**
     * People for a search: public entries whose name matches [term] and who are actors or directors, best match
     * first. Each comes back with its verified entity, so its filmography can open.
     */
    fun searchPeople(term: String, limit: Int = 8): List<CameoPersonCredit> {
        val query = term.trim().takeIf { it.length in 3..80 && it.none(Char::isISOControl) } ?: return emptyList()
        // Full-text search ranks well-known people first ("hanks" finds Tom Hanks); the label search adds names that
        // start with the words typed.
        val ranked = runCatching { query("$query haswbstatement:P31=Q5", 12) }.getOrDefault(emptyList())
        val request = "$API?action=wbsearchentities&format=json&language=en&type=item&limit=20&search=${Net.encode(query)}"
        val matches = runCatching { get(request).optJSONArray("search") }.getOrNull()
        val prefixed = if (matches == null) emptyList() else (0 until minOf(matches.length(), 20)).mapNotNull { index ->
            matches.optJSONObject(index)?.optString("id")?.takeIf(ENTITY::matches)
        }
        val ids = (ranked + prefixed).distinct()
        if (ids.isEmpty()) return emptyList()
        val found = entities(ids).associateBy { it.optString("id") }
        val people = ids.mapNotNull { id ->
            val entity = found[id]?.takeIf { "Q5" in linked(it, "P31") } ?: return@mapNotNull null
            val jobs = linked(entity, "P106")
            val role = when {
                jobs.any { it in CAST_JOBS } -> "cast"
                jobs.any { it in DIRECTOR_JOBS } -> "director"
                else -> return@mapNotNull null
            }
            person(entity, role)
        }.distinctBy { it.id }.take(limit)
        return withPortraits(people)
    }

    /**
     * A credit whose films can be looked up. One that came with its public entry is returned as it is. A credit
     * that is only a name (the catalogue's own cast list has no more) is matched to the people of exactly that
     * name whose work fits the role: the one credited in [work] when that title lists its people, otherwise the
     * best known of them. Null when nobody of that name is found.
     */
    fun resolve(person: CameoPersonCredit, work: String? = null): CameoPersonCredit? {
        if (ENTITY.matches(person.id)) return person
        val term = person.name.trim().takeIf { it.length in 2..80 && it.none(Char::isISOControl) } ?: return null
        val director = person.role == "director"
        val key = "who:${person.role}:${plain(term)}:${work.orEmpty()}"
        remembered?.people(key)?.firstOrNull()?.let { return it.copy(character = person.character) }
        val occupations = if (director) DIRECTOR_JOBS else CAST_JOBS
        val request = "$API?action=wbsearchentities&format=json&language=en&type=item&limit=20&search=${Net.encode(term)}"
        val matches = get(request).optJSONArray("search") ?: return null
        val wanted = plain(term)
        // The service lists the best known entry first; that order is kept.
        val ids = (0 until minOf(matches.length(), 20)).mapNotNull { index ->
            val item = matches.optJSONObject(index) ?: return@mapNotNull null
            val names = listOf(item.optString("label"), item.optJSONObject("match")?.optString("text").orEmpty())
            item.optString("id").takeIf { id -> ENTITY.matches(id) && names.any { plain(it) == wanted } }
        }.distinct()
        if (ids.isEmpty()) return null
        val found = entities(ids).associateBy { it.optString("id") }
        val people = ids.mapNotNull(found::get).filter { "Q5" in linked(it, "P31") && linked(it, "P106").any { job -> job in occupations } }
        if (people.isEmpty()) return null
        val chosen = if (people.size == 1 || work == null || !IMDB.matches(work)) people.first() else {
            val relation = if (director) "P57" else "P161"
            val credited = runCatching {
                entities(query("haswbstatement:P345=$work", 6)).filter { work in strings(it, "P345") }.flatMap { linked(it, relation) }.toSet()
            }.getOrDefault(emptySet())
            people.firstOrNull { it.optString("id") in credited } ?: people.first()
        }
        return person(chosen, person.role)?.also { remembered?.putPeople(key, listOf(it)) }?.copy(character = person.character)
    }

    /** Lower case without accents, so "Penelope Cruz" finds "Penélope Cruz". */
    private fun plain(name: String) = java.text.Normalizer.normalize(name.trim(), java.text.Normalizer.Form.NFD)
        .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }.lowercase(Locale.ROOT)

    fun filmography(person: CameoPersonCredit): List<MediaItemData> {
        require(ENTITY.matches(person.id)) { "This catalog credit has no verified person identity." }
        val relation = if (person.role == "director") "P57" else "P161"
        val key = "films:$relation:${person.id}"
        remembered?.titles(key)?.let { return it }
        // An app the service cannot identify is allowed few requests: 25 titles then take one request, not two.
        val most = if (CameoFilmDatabase.identified) 40 else 25
        return entities(query("haswbstatement:$relation=${person.id} haswbstatement:P345", most))
            .filter { person.id in linked(it, relation) }
            .mapNotNull { work ->
                val id = strings(work, "P345").filter(IMDB::matches).distinct().singleOrNull() ?: return@mapNotNull null
                val kind = linked(work, "P31").mapNotNull { entity ->
                    when (entity) {
                        in FILMS -> "movie"
                        in SHOWS -> "series"
                        else -> null
                    }
                }.distinct().singleOrNull() ?: return@mapNotNull null
                val title = label(work).ifBlank { return@mapNotNull null }
                val year = values(work, "P577").asSequence().mapNotNull { value ->
                    (value as? JSONObject)?.optString("time")?.let { YEAR.find(it)?.groupValues?.get(1) }
                }.minOrNull().orEmpty()
                MediaItemData(id, kind, title, year, poster = "https://images.metahub.space/poster/medium/$id/img")
            }.distinctBy { it.type to it.imdbId }.sortedWith(compareByDescending<MediaItemData> { it.year }.thenBy { it.title })
            .also { if (it.isNotEmpty()) remembered?.putTitles(key, it) }
    }

    private fun query(term: String, limit: Int): List<String> {
        val found = get("$API?action=query&list=search&srnamespace=0&srlimit=$limit&format=json&srsearch=${Net.encode(term)}")
            .optJSONObject("query")?.optJSONArray("search") ?: return emptyList()
        return (0 until minOf(found.length(), limit)).mapNotNull { index ->
            found.optJSONObject(index)?.optString("title")?.takeIf(ENTITY::matches)
        }
    }

    private fun entities(ids: List<String>): List<JSONObject> =
        ids.asSequence().filter(ENTITY::matches).distinct().take(50).toList().chunked(25).flatMap { batch ->
            val payload = get("$API?action=wbgetentities&format=json&languages=en&props=labels%7Cclaims&ids=${Net.encode(batch.joinToString("|"))}")
                .optJSONObject("entities") ?: return@flatMap emptyList()
            batch.mapNotNull { id -> payload.optJSONObject(id)?.takeIf { it.optString("id") == id } }
        }

    private fun person(entity: JSONObject, role: String): CameoPersonCredit? {
        val id = entity.optString("id").takeIf(ENTITY::matches) ?: return null
        val name = label(entity).ifBlank { return null }
        val filename = strings(entity, "P18").firstOrNull()?.let { CameoCommonsPortraits.fileName(it) }
        return CameoPersonCredit(id, name, role, portraitFile = filename)
    }

    private fun withPortraits(people: List<CameoPersonCredit>): List<CameoPersonCredit> {
        val found = photos.lookup(people.mapNotNull { if (it.portrait == null) it.portraitFile else null })
        if (found.isEmpty()) return people
        return people.map { person ->
            val photo = person.portraitFile?.let(found::get)
            if (person.portrait != null || photo == null) person else person.copy(portrait = photo)
        }
    }

    private fun sameName(first: String, second: String) = first.trim().lowercase(Locale.ROOT) == second.trim().lowercase(Locale.ROOT)
    private fun label(entity: JSONObject) = entity.optJSONObject("labels")?.optJSONObject("en")?.optString("value")
        ?.trim()?.take(200)?.takeUnless { it.any(Char::isISOControl) }.orEmpty()

    private fun linked(entity: JSONObject, property: String) =
        values(entity, property).mapNotNull { (it as? JSONObject)?.optString("id")?.takeIf(ENTITY::matches) }

    private fun strings(entity: JSONObject, property: String) = values(entity, property).mapNotNull { it as? String }

    private fun values(entity: JSONObject, property: String): List<Any> {
        val statements = entity.optJSONObject("claims")?.optJSONArray(property) ?: return emptyList()
        return (0 until minOf(statements.length(), 150)).mapNotNull { index ->
            statements.optJSONObject(index)?.takeUnless { it.optString("rank") == "deprecated" }
                ?.optJSONObject("mainsnak")?.optJSONObject("datavalue")?.opt("value")
        }
    }

    private companion object {
        const val API = "https://www.wikidata.org/w/api.php"
        val ENTITY = Regex("Q[1-9][0-9]{0,14}")
        val IMDB = Regex("tt[0-9]{5,12}")
        val YEAR = Regex("^\\+(1[89][0-9]{2}|20[0-9]{2})-")
        val CAST_JOBS = setOf("Q33999", "Q10800557", "Q10798782", "Q2405480", "Q2259451")
        val DIRECTOR_JOBS = setOf("Q2526255", "Q2050697", "Q3455803")
        val FILMS = setOf("Q11424", "Q506240", "Q202866", "Q24862", "Q29168811")
        val SHOWS = setOf("Q5398426", "Q1259759", "Q581714", "Q15416", "Q3464665")
    }
}
