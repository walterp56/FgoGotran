package com.fgogotran.di

import android.content.Context
import com.fgogotran.diagnostic.DiagnosticEventStore
import com.fgogotran.terminology.LocalGlossaryDao
import com.fgogotran.terminology.LocalGlossaryDatabase
import com.fgogotran.terminology.TermDao
import com.fgogotran.terminology.TermDatabase
import com.fgogotran.translation.TranslationCacheDb
import com.fgogotran.translation.TranslationCacheDao
import com.fgogotran.util.FgoLogger
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Hilt DI module providing singleton-scoped database instances.
 *
 * Provides the persistent stores used by the translation pipeline.
 */
@Module
@InstallIn(SingletonComponent::class)
object DiModule {

    @Provides
    @Singleton
    fun provideTermDatabase(
        @ApplicationContext context: Context,
        diagnosticEventStore: DiagnosticEventStore
    ): TermDatabase {
        FgoLogger.info("DI", "Providing TermDatabase")
        return TermDatabase.create(context) { error ->
            diagnosticEventStore.record(
                level = DiagnosticEventStore.LEVEL_WARNING,
                category = DiagnosticEventStore.CATEGORY_DATA_UPDATE,
                eventId = "term_db_recreated",
                title = "术语库损坏已自动重建",
                message = error.message.orEmpty().ifBlank { error::class.java.simpleName },
                errorCode = error::class.java.simpleName,
                throwable = error
            )
        }
    }

    @Provides
    @Singleton
    fun provideTermDao(db: TermDatabase): TermDao {
        return db.termDao()
    }

    @Provides
    @Singleton
    fun provideLocalGlossaryDatabase(@ApplicationContext context: Context): LocalGlossaryDatabase {
        FgoLogger.info("DI", "Providing LocalGlossaryDatabase")
        return LocalGlossaryDatabase.create(context)
    }

    @Provides
    @Singleton
    fun provideLocalGlossaryDao(db: LocalGlossaryDatabase): LocalGlossaryDao {
        return db.localGlossaryDao()
    }

    @Provides
    @Singleton
    fun provideTranslationCacheDb(@ApplicationContext context: Context): TranslationCacheDb {
        FgoLogger.info("DI", "Providing TranslationCacheDb")
        return TranslationCacheDb.create(context)
    }

    @Provides
    @Singleton
    fun provideTranslationCacheDao(db: TranslationCacheDb): TranslationCacheDao {
        return db.cacheDao()
    }
}
