@file:OptIn(ExperimentalFoundationApi::class)

package com.chillfy.app

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.concurrent.thread

@Composable
fun SheetContent(sheet: Sheet) {
    when (sheet) {
        is Sheet.TrackMenu -> TrackMenuSheet(sheet)
        is Sheet.AddTo -> AddToSheet(sheet.tracks)
        is Sheet.Menu -> CollectionMenuSheet(sheet)
        Sheet.Create -> CreateSheet()
        Sheet.LibrarySort -> SortSheet()
        is Sheet.Artists -> ArtistsSheet(sheet.track)
        Sheet.Sleep -> SleepSheet()
    }
}

@Composable
private fun SheetHeader(title: String, subtitle: String, art: @Composable (Modifier) -> Unit) {
    val look = LocalLook.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        art(Modifier.size(52.dp).clip(RoundedCornerShape(if (look.terminal) 0.dp else 4.dp)))
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(title, style = look.body(16.sp, FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotEmpty()) Text(subtitle, style = look.body(13.sp, color = look.theme.sub), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    Divider(Modifier.padding(top = 8.dp, bottom = 4.dp))
}

@Composable
private fun SheetItem(icon: ImageVector, label: String, tint: Color? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val look = LocalLook.current
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(24.dp), tint = tint ?: look.theme.sub)
        Spacer(Modifier.width(18.dp))
        Text(label, style = look.body(15.sp, FontWeight.Medium, if (enabled) look.theme.text else look.theme.sub))
    }
}

// ---------------------------------------------------------------- a song's menu

@Composable
private fun TrackMenuSheet(s: Sheet.TrackMenu) {
    val context = LocalContext.current
    val app = context.chill
    val ui = app.ui
    val look = LocalLook.current
    val lib = libState()
    val dl = dlState()
    val t = s.track
    fun close() {
        ui.sheet = null
    }
    SheetHeader(t.title, t.artist) { Art(t.thumb, it, maxPx = 150) }
    val liked = lib.isLiked(t.id)
    SheetItem(ChillIcons.Heart, if (liked) "Remove from Liked Songs" else "Add to Liked Songs", tint = if (liked) look.accent else null) {
        app.toggleLike(t)
        close()
    }
    SheetItem(ChillIcons.PlaylistAdd, "Add to playlist") { ui.sheet = Sheet.AddTo(listOf(t)) }
    val inPlaylist = s.playlistId?.let { lib.playlist(it) }
    if (inPlaylist != null) {
        SheetItem(ChillIcons.RemoveCircle, "Remove from this playlist") {
            app.library.removeFromPlaylist(inPlaylist.id, t.id)
            if (inPlaylist.download) app.downloads.sync(context)
            ui.toast("Removed from ${inPlaylist.name}")
            close()
        }
    }
    when {
        lib.isDownloaded(t.id) -> SheetItem(ChillIcons.DownloadCircle, "Remove download", tint = look.accent) {
            app.removeTrackDownload(t)
            close()
        }
        dl.job(t.id) != null -> SheetItem(ChillIcons.Clock, "Downloading…", enabled = false) {}
        else -> SheetItem(ChillIcons.DownloadCircle, "Download") {
            app.downloadTrack(context, t)
            close()
        }
    }
    if (s.queueIndex != null) {
        SheetItem(ChillIcons.RemoveCircle, "Remove from queue") {
            app.hub.removeAt(s.queueIndex)
            close()
        }
    } else {
        SheetItem(ChillIcons.Queue, "Add to queue") {
            app.hub.addToQueue(listOf(t))
            ui.toast("Added to queue")
            close()
        }
    }
    if (t.albumId > 0) {
        SheetItem(ChillIcons.Album, "Go to album") {
            close()
            app.goAlbum(t)
        }
    }
    SheetItem(ChillIcons.Person, if (t.artist.contains(", ")) "Go to artists" else "Go to artist") {
        close()
        app.goArtist(t)
    }
    SheetItem(ChillIcons.Radio, "Go to song radio") {
        close()
        app.radio(t)
    }
    SheetItem(ChillIcons.Share, "Share") {
        close()
        app.share(context, shareText(t))
    }
}

// ---------------------------------------------------------------- add to playlist

@Composable
private fun AddToSheet(tracks: List<Track>) {
    val context = LocalContext.current
    val app = context.chill
    val ui = app.ui
    val look = LocalLook.current
    val lib = libState()
    val initial = remember {
        lib.playlists.filter { p -> p.tracks.mapTo(HashSet()) { it.id }.containsAll(tracks.map { it.id }) }.map { it.id }.toSet()
    }
    val initialLiked = remember { tracks.all { lib.isLiked(it.id) } }
    val chosen = remember { mutableStateListOf<String>().apply { addAll(initial) } }
    var liked by remember { mutableStateOf(initialLiked) }
    SheetTitle(if (tracks.size == 1) "Add to playlist" else "Add ${songsLabel(tracks.size)} to playlist")
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        PillButton("New playlist", primary = true) {
            ui.sheet = null
            ui.naming = tracks
        }
    }
    Text("Saved in", style = look.body(14.sp, FontWeight.Bold), modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 4.dp))
    CheckRow("Liked Songs", songsLabel(lib.liked.size), liked, { LikedArt(it) }) { liked = !liked }
    lib.playlists.sortedByDescending { it.modified }.forEach { p ->
        CheckRow(p.name, songsLabel(p.tracks.size), p.id in chosen, { RefArt(p.ref(), lib, it, maxPx = 150) }) {
            if (p.id in chosen) chosen.remove(p.id) else chosen.add(p.id)
        }
    }
    Box(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
        PillButton("Done", primary = true) {
            val added = chosen.filter { it !in initial }
            val removed = initial.filter { it !in chosen }
            added.forEach { app.library.addToPlaylist(it, tracks) }
            removed.forEach { id -> tracks.forEach { app.library.removeFromPlaylist(id, it.id) } }
            if (liked != initialLiked) tracks.forEach { app.library.setLiked(it, liked) }
            val changed = added.isNotEmpty() || removed.isNotEmpty() || liked != initialLiked
            if (changed) app.downloads.sync(context)
            ui.sheet = null
            when {
                !changed -> {}
                added.size == 1 && removed.isEmpty() && liked == initialLiked -> ui.toast("Added to ${lib.playlist(added[0])?.name ?: "playlist"}")
                added.isEmpty() && removed.isEmpty() -> ui.toast(if (liked) "Added to Liked Songs" else "Removed from Liked Songs")
                else -> ui.toast("Changes saved")
            }
        }
    }
}

@Composable
private fun CheckRow(title: String, subtitle: String, checked: Boolean, art: @Composable (Modifier) -> Unit, onClick: () -> Unit) {
    val look = LocalLook.current
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        art(Modifier.size(52.dp).clip(RoundedCornerShape(if (look.terminal) 0.dp else 4.dp)))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title, style = look.body(15.sp, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = look.body(13.sp, color = look.theme.sub), maxLines = 1)
        }
        Box(
            Modifier.size(24.dp).clip(CircleShape).background(if (checked) look.accent else Color.Transparent)
                .then(if (checked) Modifier else Modifier.background(Color.Transparent)),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) Icon(ChillIcons.Check, "Selected", Modifier.size(16.dp), tint = look.theme.ink)
            else Icon(ChillIcons.AddCircle, "Not selected", Modifier.size(24.dp), tint = look.theme.sub)
        }
    }
}

// ---------------------------------------------------------------- album / playlist / artist menus

@Composable
private fun CollectionMenuSheet(s: Sheet.Menu) {
    val context = LocalContext.current
    val app = context.chill
    val ui = app.ui
    val look = LocalLook.current
    val lib = libState()
    val r = s.ref
    fun close() {
        ui.sheet = null
    }
    SheetHeader(r.title, r.subtitle.ifEmpty { kindLabel(r) }) { RefArt(r, lib, it, maxPx = 150) }
    when (r.type) {
        "album" -> s.album?.let { a ->
            val saved = lib.savedAlbum(a.id)
            SheetItem(
                if (saved != null) ChillIcons.Check else ChillIcons.AddCircle,
                if (saved != null) "Remove from Your Library" else "Add to Your Library", tint = if (saved != null) look.accent else null,
            ) {
                app.library.setAlbumSaved(a, saved == null)
                if (saved?.download == true) app.downloads.sync(context)
                ui.toast(if (saved == null) "Added to Your Library" else "Removed from Your Library")
                close()
            }
            SheetItem(ChillIcons.DownloadCircle, if (saved?.download == true) "Remove download" else "Download") {
                close()
                app.setCollectionDownload(context, r, saved?.download != true, album = a)
            }
            SheetItem(ChillIcons.Person, "Go to artist") {
                close()
                app.openArtist(a.artistId, a.artist)
            }
        }
        "playlist" -> s.playlist?.let { p ->
            val saved = lib.savedPlaylist(p.id)
            SheetItem(
                if (saved != null) ChillIcons.Check else ChillIcons.AddCircle,
                if (saved != null) "Remove from Your Library" else "Add to Your Library", tint = if (saved != null) look.accent else null,
            ) {
                app.library.setPlaylistSaved(p, saved == null)
                if (saved?.download == true) app.downloads.sync(context)
                ui.toast(if (saved == null) "Added to Your Library" else "Removed from Your Library")
                close()
            }
            SheetItem(ChillIcons.DownloadCircle, if (saved?.download == true) "Remove download" else "Download") {
                close()
                app.setCollectionDownload(context, r, saved?.download != true, playlist = p)
            }
        }
        "user" -> lib.playlist(r.id)?.let { p ->
            SheetItem(ChillIcons.DownloadCircle, if (p.download) "Remove download" else "Download") {
                close()
                app.setCollectionDownload(context, r, !p.download)
            }
            SheetItem(ChillIcons.Add, "Add to this playlist") {
                close()
                ui.open(Ref("addsongs", p.id, "Add to this playlist"))
            }
            SheetItem(ChillIcons.Edit, "Edit playlist") {
                close()
                ui.dialog = Dialog.EditPlaylist(p.id)
            }
            SheetItem(ChillIcons.Delete, "Delete playlist") {
                close()
                ui.dialog = Dialog.Confirm("Delete playlist?", "This will delete “${p.name}” from Your Library.", "Delete") {
                    if (ui.current.key == r.key) ui.back()
                    app.library.deletePlaylist(p.id)
                    app.downloads.sync(context)
                    ui.toast("Playlist deleted")
                }
            }
        }
        "liked" -> SheetItem(ChillIcons.DownloadCircle, if (lib.likedDownload) "Remove download" else "Download") {
            close()
            app.setCollectionDownload(context, r, !lib.likedDownload)
        }
        "artist" -> s.artist?.let { a ->
            val following = lib.following(a.id)
            SheetItem(if (following) ChillIcons.Check else ChillIcons.Person, if (following) "Unfollow" else "Follow", tint = if (following) look.accent else null) {
                app.library.setFollowing(a, !following)
                ui.toast(if (following) "Unfollowed ${a.name}" else "Following ${a.name}")
                close()
            }
            SheetItem(ChillIcons.Radio, "Go to artist radio") {
                close()
                ui.open(mixRef(a))
            }
        }
        "chart", "mix" -> if (s.tracks.isNotEmpty()) {
            SheetItem(ChillIcons.AddCircle, "Save as a playlist") {
                val p = app.library.createPlaylist(r.title, s.tracks, r.subtitle, r.image, source = r.key)
                close()
                ui.toast("Saved to Your Library")
                ui.open(p.ref())
            }
        }
        "downloads" -> SheetItem(ChillIcons.Delete, "Remove all downloads", enabled = lib.downloads.isNotEmpty()) {
            close()
            app.confirmRemoveAllDownloads(context)
        }
    }
    if (s.tracks.isNotEmpty()) {
        SheetItem(ChillIcons.Queue, "Add to queue") {
            app.hub.addToQueue(s.tracks)
            ui.toast(if (s.tracks.size == 1) "Added to queue" else "${songsLabel(s.tracks.size)} added to queue")
            close()
        }
        SheetItem(ChillIcons.PlaylistAdd, if (r.type == "user") "Add to other playlist" else "Add to playlist") { ui.sheet = Sheet.AddTo(s.tracks) }
    }
    if (r.type in setOf("album", "artist", "playlist")) {
        SheetItem(ChillIcons.Share, "Share") {
            close()
            app.share(context, shareText(r))
        }
    }
}

/** Turns off every download toggle and deletes every downloaded song, after asking. */
fun ChillFyApp.confirmRemoveAllDownloads(context: Context) {
    ui.dialog = Dialog.Confirm(
        "Remove all downloads?",
        "Every downloaded song will be deleted from this phone, and download is turned off on your playlists and albums.",
        "Remove",
    ) {
        val st = library.state.value
        downloads.cancelAll()
        library.setLikedDownload(false)
        st.playlists.filter { it.download }.forEach { library.setPlaylistDownload(it.id, false) }
        st.albums.filter { it.download }.forEach { library.setAlbumDownload(it.album, false) }
        st.saved.filter { it.download }.forEach { library.setSavedPlaylistDownload(it.playlist, false) }
        library.clearFailed()
        thread(name = "remove-downloads") {
            library.removeAllDownloads()
            downloads.sync(context)
        }
        ui.toast("Removed all downloads")
    }
}

// ---------------------------------------------------------------- create, sort, artists, sleep

@Composable
private fun CreateSheet() {
    val app = LocalContext.current.chill
    val ui = app.ui
    BigOption(ChillIcons.Note, "Playlist", "Build a playlist with songs") {
        ui.sheet = null
        ui.naming = emptyList()
    }
    BigOption(ChillIcons.Link, "Import from Spotify", "Turn a Spotify playlist, album or song link into a ChillFy playlist") {
        ui.open(Ref("import", "import", "Import"))
    }
}

@Composable
private fun BigOption(icon: ImageVector, title: String, text: String, onClick: () -> Unit) {
    val look = LocalLook.current
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(52.dp).clip(CircleShape).background(look.chipBg), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(26.dp), tint = look.theme.text)
        }
        Column(Modifier.padding(start = 16.dp)) {
            Text(title, style = look.body(16.sp, FontWeight.Bold))
            Text(text, style = look.body(13.sp, color = look.theme.sub))
        }
    }
}

@Composable
private fun SortSheet() {
    val app = LocalContext.current.chill
    val look = LocalLook.current
    val sort = app.prefs.librarySort.value
    SheetTitle("Sort by")
    SORT_LABELS.forEach { (key, label) ->
        Row(
            Modifier.fillMaxWidth().clickable {
                app.prefs.setLibrarySort(key)
                app.ui.sheet = null
            }.padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = look.body(15.sp, FontWeight.Medium, if (sort == key) look.accent else look.theme.text), modifier = Modifier.weight(1f))
            if (sort == key) Icon(ChillIcons.Check, "Selected", Modifier.size(22.dp), tint = look.accent)
        }
    }
}

@Composable
private fun ArtistsSheet(t: Track) {
    val app = LocalContext.current.chill
    val names = t.artist.split(", ").map { it.trim() }.filter { it.isNotEmpty() }
    SheetTitle("Artists")
    names.forEachIndexed { i, n ->
        val found = rememberLoad("findArtist:$n") {
            if (i == 0 && t.artistId > 0) app.catalog.artist(t.artistId) else app.catalog.searchArtist(n) ?: Artist(0, n)
        }
        val a = found.value
        ListRow(n, "Artist", circle = true, artSize = 48.dp, onClick = {
            app.ui.sheet = null
            if (a != null && a.id > 0) app.ui.open(a.ref()) else app.openArtist(0, n)
        }) { Art(a?.pictureSmall, it, CircleShape, 150, ChillIcons.Person) }
    }
}

@Composable
private fun SleepSheet() {
    val app = LocalContext.current.chill
    val ui = app.ui
    val look = LocalLook.current
    val play = playState()
    SheetTitle("Sleep timer")
    if (ui.sleepAt > 0) {
        val left = ((ui.sleepAt - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0) + 1
        Text("Your music will stop in about $left min", style = look.body(14.sp, color = look.accent), modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        SheetItem(ChillIcons.Close, "Turn off timer") {
            ui.setSleep(0)
            ui.toast("Sleep timer off")
            ui.sheet = null
        }
    }
    for (m in listOf(5, 10, 15, 30, 45, 60)) {
        val label = if (m == 60) "1 hour" else "$m minutes"
        SheetItem(ChillIcons.Timer, label) {
            ui.setSleep(m * 60_000L) { app.hub.pause() }
            ui.toast("Sleep timer set: $label")
            ui.sheet = null
        }
    }
    if (play.track != null && play.durationMs > 0) {
        SheetItem(ChillIcons.Note, "End of song") {
            val left = (play.durationMs - app.hub.position()).coerceAtLeast(1000L)
            ui.setSleep(left + 400) { app.hub.pause() }
            ui.toast("Your music will stop at the end of this song")
            ui.sheet = null
        }
    }
}

// ---------------------------------------------------------------- new playlist name

@Composable
fun NamingScreen(tracks: List<Track>) {
    val app = LocalContext.current.chill
    val ui = app.ui
    val look = LocalLook.current
    val initial = remember { app.library.nextPlaylistName() }
    var field by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(200)
        try {
            focus.requestFocus()
        } catch (_: Exception) {
        }
    }
    fun create() {
        val name = field.text.trim().ifEmpty { initial }
        val p = app.library.createPlaylist(name, tracks)
        ui.naming = null
        if (tracks.isNotEmpty()) {
            app.downloads.sync(app)
            ui.toast("Added to $name")
        }
        ui.open(p.ref())
    }
    val top = if (look.midnight) Color(0xFF5A5A5A) else look.theme.solid
    Box(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(top, look.bg)))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
    ) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            Text("Give your playlist a name", style = look.display(24.sp), textAlign = TextAlign.Center)
            Spacer(Modifier.height(40.dp))
            BasicTextField(
                value = field,
                onValueChange = { field = it },
                singleLine = true,
                textStyle = look.display(30.sp).copy(textAlign = TextAlign.Center),
                cursorBrush = SolidColor(look.accent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { create() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(look.theme.sub))
            Spacer(Modifier.height(40.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                PillButton("Cancel", primary = false) { ui.naming = null }
                PillButton("Create") { create() }
            }
        }
    }
}

// ---------------------------------------------------------------- dialogs

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val look = LocalLook.current
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.padding(horizontal = 36.dp).fillMaxWidth().clip(RoundedCornerShape(if (look.terminal) 0.dp else 12.dp))
                .background(if (look.midnight) Color(0xFF282828) else look.theme.solid)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .padding(horizontal = 22.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, style = look.display(19.sp), textAlign = TextAlign.Center)
            Spacer(Modifier.height(10.dp))
            Text(text, style = look.body(14.sp, color = look.theme.sub), textAlign = TextAlign.Center)
            Spacer(Modifier.height(22.dp))
            PillButton(confirm, onClick = onConfirm)
            Text(
                "Cancel", style = look.body(15.sp, FontWeight.Bold),
                modifier = Modifier.padding(top = 8.dp).clip(RoundedCornerShape(50)).clickable(onClick = onDismiss).padding(horizontal = 20.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
fun EditPlaylistDialog(id: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val app = context.chill
    val look = LocalLook.current
    val lib = libState()
    val p = lib.playlist(id)
    if (p == null) {
        SideEffect { onDismiss() }
        return
    }
    var name by remember { mutableStateOf(p.name) }
    var desc by remember { mutableStateOf(p.description) }
    val removed = remember { mutableStateListOf<String>() }
    val tracks = p.tracks.filter { it.id !in removed }
    val covers = tracks.map { it.cover }.filter { it.isNotEmpty() }.distinct().take(4)
    fun save() {
        app.library.editPlaylist(p.id, name.trim().ifEmpty { p.name }, desc.trim())
        removed.forEach { app.library.removeFromPlaylist(p.id, it) }
        if (removed.isNotEmpty() && p.download) app.downloads.sync(context)
        onDismiss()
        app.ui.toast("Playlist updated")
    }
    Column(
        Modifier.fillMaxSize().background(look.bg).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .statusBarsPadding().navigationBarsPadding().imePadding(),
    ) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(ChillIcons.Close, "Cancel") { onDismiss() }
            Text("Edit playlist", style = look.body(16.sp, FontWeight.Bold), modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
            Text(
                "Save", style = look.body(15.sp, FontWeight.Bold, look.accent),
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable { save() }.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
        LazyColumn(Modifier.weight(1f)) {
            item {
                Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                    if (covers.size >= 4) Mosaic(covers, Modifier.size(150.dp), maxPx = 400) else Art(covers.firstOrNull() ?: p.image, Modifier.size(150.dp), maxPx = 400)
                }
            }
            item { EditField(name, "Playlist name", look.display(22.sp)) { name = it } }
            item { EditField(desc, "Add description", look.body(14.sp)) { desc = it } }
            item { Spacer(Modifier.height(10.dp)) }
            items(tracks.size, key = { tracks[it].id }) { i ->
                val t = tracks[i]
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconBtn(ChillIcons.RemoveCircle, "Remove ${t.title}", tint = look.theme.sub) { removed.add(t.id) }
                    Art(t.thumb, Modifier.size(44.dp), RoundedCornerShape(3.dp), 150)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(t.title, style = look.body(15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(t.artist, style = look.body(13.sp, color = look.theme.sub), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun EditField(value: String, placeholder: String, style: androidx.compose.ui.text.TextStyle, onChange: (String) -> Unit) {
    val look = LocalLook.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            textStyle = style.copy(textAlign = TextAlign.Center),
            cursorBrush = SolidColor(look.accent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (value.isEmpty()) Text(placeholder, style = style.copy(color = look.theme.sub, textAlign = TextAlign.Center))
                    inner()
                }
            },
        )
        Spacer(Modifier.height(4.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(look.theme.line))
    }
}
