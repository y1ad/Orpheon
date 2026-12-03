/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.catalog

import app.myspoti.api.Album
import app.myspoti.api.AlbumRef
import app.myspoti.api.Artist
import app.myspoti.api.ArtistRef
import app.myspoti.api.Image
import app.myspoti.api.Page
import app.myspoti.api.Track
import kotlinx.serialization.json.JsonObject

/** Where the SoundCloud API of this build runs: the project at https://github.com/y1ad/soundcloud-api on Vercel. */
const val SOUNDCLOUD_API = "https://soundcloud-api-nu.vercel.app"

/** Its `API_KEY`, when the project sets one (empty: none). */
const val SOUNDCLOUD_KEY = ""

/**
 * SoundCloud, through its own small API (see [SOUNDCLOUD_API]): the songs, sets and artists people upload, which no
 * other catalog lists. No ISRC lookup, no related artists. A track alone has no album, so each one is its own
 * single (`soundcloud:album:track-<id>`): it shows a cover and opens like the single of any catalog. The sound of
 * a `soundcloud:track:<id>` comes from an audio source (the SoundCloud extension).
 */
class SoundCloud(
    private val fetch: Fetch,
    private val base: String = SOUNDCLOUD_API,
    private val key: String = SOUNDCLOUD_KEY,
) : MetadataProvider {
    override val id = "soundcloud"

    private suspend fun call(path: String): JsonObject {
        val keyPart = if (key.isNotEmpty()) "${if ('?' in path) '&' else '?'}key=${key.q()}" else ""
        val r = fetch.get(base.trimEnd('/') + path + keyPart)
        if (r.status == 404) throw NotFound(id, path)
        return parseObject(id, r.body)
    }

    private fun <T> page(o: JsonObject, offset: Int, limit: Int, map: (JsonObject) -> T): Page<T> {
        val items = o.objects("items").map(map)
        return Page(items, offset, maxOf(o.int("total") ?: 0, offset + items.size), (offset + limit).takeIf { o.bool("next") == true })
    }

    override suspend fun searchTracks(query: String, offset: Int, limit: Int): Page<Hit> =
        page(call("/api/search?type=tracks&q=${query.q()}&offset=$offset&limit=$limit"), offset, limit, ::hit)

    override suspend fun searchAlbums(query: String, offset: Int, limit: Int): Page<Album> =
        page(call("/api/search?type=albums&q=${query.q()}&offset=$offset&limit=$limit"), offset, limit, ::album)

    override suspend fun searchArtists(query: String, offset: Int, limit: Int): Page<Artist> =
        page(call("/api/search?type=artists&q=${query.q()}&offset=$offset&limit=$limit"), offset, limit, ::artist)

    override suspend fun find(title: String, artist: String, limit: Int): List<Hit> = searchTracks("$artist $title", 0, limit).items

    /** SoundCloud does not search by ISRC. */
    override suspend fun byIsrc(isrc: String): List<Hit> = emptyList()

    override suspend fun track(id: String): Hit = hit(call("/api/track?id=${id.q()}"))

    override suspend fun album(id: String): Album {
        if (!id.startsWith(SINGLE)) return album(call("/api/album?id=${id.q()}"))
        val t = call("/api/track?id=${id.removePrefix(SINGLE).q()}")
        return Album(
            uri = uri("album", id),
            name = t.str("title").orEmpty(),
            artists = artists(t),
            images = art(t),
            type = "single",
            releaseDate = t.str("releaseDate"),
            trackCount = 1,
        )
    }

    override suspend fun albumTracks(id: String, offset: Int, limit: Int): Page<Hit> {
        if (id.startsWith(SINGLE)) {
            val all = if (offset == 0) listOf(track(id.removePrefix(SINGLE))) else emptyList()
            return pageOf(all, offset, 1, limit)
        }
        return page(call("/api/album-tracks?id=${id.q()}&offset=$offset&limit=$limit"), offset, limit, ::hit)
    }

    override suspend fun artist(id: String): Artist = artist(call("/api/artist?id=${id.q()}"))

    override suspend fun topTracks(id: String): List<Hit> = call("/api/artist-tracks?id=${id.q()}&limit=10").objects("items").map(::hit)

    override suspend fun discography(id: String, offset: Int, limit: Int): Page<Album> =
        page(call("/api/artist-albums?id=${id.q()}&offset=$offset&limit=$limit"), offset, limit, ::album)

    /** SoundCloud knows no related artists. */
    override suspend fun related(id: String): List<Artist> = emptyList()

    private fun uri(kind: String, itemId: String?) = ItemUri(id, kind, itemId.orEmpty()).toString()

    private fun art(o: JsonObject) = listOfNotNull(o.str("art")?.let { Image(it, 500, 500) })

    private fun artists(o: JsonObject): List<ArtistRef> =
        o.str("artistId")?.let { listOf(ArtistRef(uri("artist", it), o.str("artist").orEmpty())) }.orEmpty()

    private fun hit(o: JsonObject): Hit {
        val trackId = o.str("id").orEmpty()
        return Hit(
            Track(
                uri = uri("track", trackId),
                name = o.str("title").orEmpty(),
                durationMs = o.long("durationMs") ?: 0,
                artists = artists(o),
                album = AlbumRef(uri("album", SINGLE + trackId), o.str("title").orEmpty(), art(o)),
                explicit = o.bool("explicit") == true,
                playable = o.bool("playable") != false,
            ),
            isrc = o.str("isrc"),
        )
    }

    private fun album(o: JsonObject) = Album(
        uri = uri("album", o.str("id")),
        name = o.str("title").orEmpty(),
        artists = artists(o),
        images = art(o),
        type = "album",
        releaseDate = o.str("releaseDate"),
        trackCount = o.int("trackCount") ?: 0,
    )

    private fun artist(o: JsonObject) = Artist(
        uri = uri("artist", o.str("id")),
        name = o.str("name").orEmpty(),
        images = art(o),
        followers = o.long("followers"),
        verified = o.bool("verified") == true,
    )

    private companion object {
        /** The id of the single made of a track alone. */
        const val SINGLE = "track-"
    }
}
