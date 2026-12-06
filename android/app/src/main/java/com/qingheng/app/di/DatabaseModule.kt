package com.qingheng.app.di

import android.content.Context
import com.qingheng.app.data.local.BookkeepingDatabase
import com.qingheng.app.data.local.dao.ProcessedNoticeDao
import com.qingheng.app.data.local.dao.SubscriptionDao
import com.qingheng.app.data.local.dao.TagDao
import com.qingheng.app.data.local.dao.TransactionDiagnosticDao
import com.qingheng.app.data.local.dao.TransactionDao
import com.qingheng.app.data.tag.TagRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

// Hilt Module：告诉 Hilt "如何创建" Database 和 DAO 实例。
// @InstallIn(SingletonComponent::class) = 全 app 单例。
// 嵌入式类比：在系统启动时初始化外设句柄，整个 app 共享同一份。
@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideBookkeepingDatabase(
        @ApplicationContext context: Context
    ): BookkeepingDatabase = BookkeepingDatabase.build(context)

    @Provides
    fun provideTransactionDao(db: BookkeepingDatabase): TransactionDao = db.transactionDao()

    @Provides
    fun provideProcessedNoticeDao(db: BookkeepingDatabase): ProcessedNoticeDao = db.processedNoticeDao()

    @Provides
    fun provideTransactionDiagnosticDao(db: BookkeepingDatabase): TransactionDiagnosticDao =
        db.transactionDiagnosticDao()

    @Provides
    fun provideSubscriptionDao(db: BookkeepingDatabase): SubscriptionDao =
        db.subscriptionDao()

    @Provides
    fun provideTagDao(db: BookkeepingDatabase): TagDao = db.tagDao()

    @Provides
    @Singleton
    fun provideTagRepository(db: BookkeepingDatabase): TagRepository = TagRepository(db)
}
