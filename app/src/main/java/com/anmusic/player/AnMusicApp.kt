package com.anmusic.player

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.anmusic.player.audio.MultiTrackPlaybackEngine
import com.anmusic.player.data.AppPersistenceRepository
import com.anmusic.player.data.LocalMediaScanner
import com.anmusic.player.subtitle.SubtitleRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

class AnMusicApp : Application() {

    lateinit var persistenceRepository: AppPersistenceRepository
        private set

    lateinit var subtitleRepository: SubtitleRepository
        private set

    lateinit var mediaScanner: LocalMediaScanner
        private set

    @OptIn(UnstableApi::class)
    val playbackEngine: MultiTrackPlaybackEngine by lazy { MultiTrackPlaybackEngine(applicationContext, persistenceRepository) }

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        persistenceRepository = AppPersistenceRepository(filesDir, noBackupFilesDir)
        subtitleRepository = SubtitleRepository(File(filesDir, "subtitles"))
        CoroutineScope(Dispatchers.IO).launch { persistenceRepository.awaitLoaded() }
        mediaScanner = LocalMediaScanner(applicationContext)
    }

    @OptIn(UnstableApi::class)
    override fun onTerminate() {
        playbackEngine.release()
        super.onTerminate()
    }
}
