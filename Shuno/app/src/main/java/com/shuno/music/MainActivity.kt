package com.shuno.music

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ShunoApp() }
    }
}

private val Ink = Color(0xFF090909)
private val Panel = Color(0xFF171717)
private val Accent = Color(0xFFB8F35A)
private val Muted = Color(0xFF999999)

@Composable
fun ShunoApp() {
    var tab by remember { mutableStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var selectedSong by remember { mutableStateOf("Nothing playing yet") }

    MaterialTheme(colorScheme = darkColorScheme(
        background = Ink, surface = Panel, primary = Accent,
        onPrimary = Ink, onBackground = Color.White, onSurface = Color.White
    )) {
        Scaffold(
            containerColor = Ink,
            bottomBar = {
                Column {
                    MiniPlayer(selectedSong, playing, onToggle = { playing = !playing })
                    NavigationBar(containerColor = Ink, contentColor = Accent) {
                        NavigationBarItem(selected = tab == 0, onClick = { tab = 0 },
                            icon = { Icon(Icons.Default.Home, null) }, label = { Text("Home") })
                        NavigationBarItem(selected = tab == 1, onClick = { tab = 1 },
                            icon = { Icon(Icons.Default.Search, null) }, label = { Text("Search") })
                        NavigationBarItem(selected = tab == 2, onClick = { tab = 2 },
                            icon = { Icon(Icons.Default.LibraryMusic, null) }, label = { Text("Library") })
                    }
                }
            }
        ) { padding ->
            when (tab) {
                0 -> HomeScreen(padding, onSongClick = { selectedSong = it; playing = true })
                1 -> SearchScreen(padding, onSongClick = { selectedSong = it; playing = true })
                else -> LibraryScreen(padding)
            }
        }
    }
}

data class Song(val title: String, val artist: String, val tag: String)

private val sampleSongs = listOf(
    Song("Night Drive", "Shuno radio", "01"),
    Song("After Hours", "Shuno radio", "02"),
    Song("Soft Focus", "Shuno radio", "03"),
    Song("Blue", "Shuno radio", "04"),
    Song("Somewhere", "Shuno radio", "05")
)

@Composable
fun HomeScreen(padding: PaddingValues, onSongClick: (String) -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(padding),
        contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 24.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("shuno", fontSize = 32.sp, fontWeight = FontWeight.Black, letterSpacing = (-1).sp)
                Spacer(Modifier.weight(1f))
                Text("YOUR SOUND, YOUR SPACE", color = Muted, fontSize = 10.sp, letterSpacing = 1.4.sp)
            }
        }
        item {
            Column {
                Text("Good evening.", fontSize = 29.sp, fontWeight = FontWeight.Bold)
                Text("Find something worth listening to.", color = Muted)
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Accent), shape = RoundedCornerShape(24.dp)) {
                Column(Modifier.fillMaxWidth().padding(22.dp)) {
                    Text("YOUR MIX", color = Ink.copy(alpha = .65f), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text("A little of
everything.", color = Ink, fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.Black)
                    Spacer(Modifier.height(18.dp))
                    Button(onClick = { onSongClick(sampleSongs.first().title) },
                        colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Accent)) {
                        Icon(Icons.Default.PlayArrow, null)
                        Text("Play mix")
                    }
                }
            }
        }
        item { SectionTitle("Made for you") }
        items(sampleSongs) { song -> SongRow(song, onClick = { onSongClick(song.title) }) }
    }
}

@Composable
fun SearchScreen(padding: PaddingValues, onSongClick: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val results = sampleSongs.filter { query.isBlank() || it.title.contains(query, true) || it.artist.contains(query, true) }
    Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 22.dp, vertical = 24.dp)) {
        Text("Search", fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(18.dp))
        OutlinedTextField(
            value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Songs, artists, albums") }, singleLine = true,
            shape = RoundedCornerShape(18.dp), leadingIcon = { Icon(Icons.Default.Search, null) }
        )
        Spacer(Modifier.height(20.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(results) { song -> SongRow(song, onClick = { onSongClick(song.title) }) }
        }
    }
}

@Composable
fun LibraryScreen(padding: PaddingValues) {
    Column(Modifier.fillMaxSize().padding(padding).padding(22.dp)) {
        Text("Your library", fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Text("Your saved music and playlists will live here.", color = Muted)
        Spacer(Modifier.height(24.dp))
        LibraryTile("Liked songs", "Your favorites", Icons.Default.FavoriteBorder)
        LibraryTile("Playlists", "Your collections", Icons.Default.LibraryMusic)
    }
}

@Composable
fun LibraryTile(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).background(Panel, RoundedCornerShape(18.dp)).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).background(Accent, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Ink)
        }
        Spacer(Modifier.width(14.dp))
        Column { Text(title, fontWeight = FontWeight.SemiBold); Text(subtitle, color = Muted, fontSize = 12.sp) }
    }
}

@Composable
fun SongRow(song: Song, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).background(Color(0xFF252525), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            Text(song.tag, color = Accent, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(song.title, fontWeight = FontWeight.SemiBold)
            Text(song.artist, color = Muted, fontSize = 12.sp)
        }
        Icon(Icons.Default.PlayArrow, null, tint = Muted)
    }
}

@Composable
fun SectionTitle(title: String) {
    Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
}

@Composable
fun MiniPlayer(song: String, playing: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp)
        .background(Panel, RoundedCornerShape(15.dp)).padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp).background(Accent, RoundedCornerShape(9.dp)), contentAlignment = Alignment.Center) {
            Text("S", color = Ink, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.width(10.dp))
        Text(song, maxLines = 1, modifier = Modifier.weight(1f), fontSize = 13.sp)
        IconButton(onClick = onToggle) {
            Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, null, tint = Accent)
        }
    }
}
