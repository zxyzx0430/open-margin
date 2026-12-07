package com.qingheng.app.billexport

import com.qingheng.app.data.local.entity.ReviewStatus
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

/** The filter chip and the CSV/xlsx cell must use one label table. */
class BillExportLabelsTest {

    @Test
    fun everyReviewStatusMatchesTheExportedCell() {
        ReviewStatus.ALL.forEach { status ->
            val row = BillExport.rows(
                listOf(
                    BillExport.Record(
                        timestampMs = 0L,
                        type = "EXPENSE",
                        amountCents = 100L,
                        category = "FOOD",
                        merchant = "Cafe",
                        account = null,
                        source = "MANUAL",
                        note = "",
                        reviewStatus = status,
                    ),
                ),
                timeZone = TimeZone.getTimeZone("UTC"),
                includeOptional = true,
            ).single()

            assertEquals(
                "label for $status",
                BillExportLabels.reviewStatus(status),
                row[10],
            )
        }
    }

    @Test
    fun unknownStatusFallsBackToItsRawValue() {
        assertEquals("future_status", BillExportLabels.reviewStatus("future_status"))
    }
}
