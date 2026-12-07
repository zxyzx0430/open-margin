package com.qingheng.app.billexport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BillExportRequestCodecTest {

    private val filter = BillExportFilter(
        startMs = 1_000,
        endMs = 2_000,
        merchants = setOf("Cafe", "CAFÉ"),
        categoryKeys = setOf("FOOD", "FOOD_COFFEE"),
        tagNames = setOf("出差", "a;b:c|d"),
        accounts = setOf("微信"),
        reviewStatuses = setOf("unverified", "confirmed"),
        minAmountCents = 100,
        maxAmountCents = 9_999,
    )

    @Test
    fun roundTripPreservesEveryField() {
        val request = BillExportRequest(
            filter = filter,
            format = BillExportFormat.XLSX,
            fields = BillExportField.ALL_SELECTION,
        )

        assertEquals(request, BillExportRequestCodec.decode(BillExportRequestCodec.encode(request)))
    }

    @Test
    fun roundTripKeepsAbsentBoundsAnEmptyStatusSelectionAndTheDefaultFields() {
        val request = BillExportRequest(
            filter = BillExportFilter(reviewStatuses = emptySet()),
            format = BillExportFormat.CSV,
            fields = BillExportField.DEFAULT_SELECTION,
        )

        val restored = BillExportRequestCodec.decode(BillExportRequestCodec.encode(request))

        assertEquals(request, restored)
        assertEquals(emptySet<String>(), restored!!.filter.reviewStatuses)
        assertEquals(BillExportField.DEFAULT_SELECTION, restored.fields)
    }

    @Test
    fun stringValuesMayContainTheEncodingSeparators() {
        val merchant = "a;b:c|d,1:2"
        val request = BillExportRequest(
            filter = BillExportFilter(
                merchants = setOf(merchant),
                categoryKeys = setOf("A;B"),
                tagNames = setOf("😀;"),
                accounts = setOf("0:0"),
            ),
            format = BillExportFormat.CSV,
            fields = BillExportField.LEGACY_SELECTION,
        )

        val restored = BillExportRequestCodec.decode(BillExportRequestCodec.encode(request))!!

        assertEquals(setOf(merchant), restored.filter.merchants)
        assertEquals(setOf("A;B"), restored.filter.categoryKeys)
        assertEquals(setOf("😀;"), restored.filter.tagNames)
        assertEquals(setOf("0:0"), restored.filter.accounts)
        assertEquals(BillExportField.LEGACY_SELECTION, restored.fields)
    }

    @Test
    fun restoringAPendingRequestReAddsTheLockedFields() {
        // Only 备注 was saved; the decoder must still restore 日期 and 金额,
        // because the writer relies on them being present.
        val restored = BillExportRequestCodec.decode(
            "v2;CSV;0;0;0;0;0;0;0;0;0;1;4:NOTE",
        )!!

        assertEquals(
            setOf(BillExportField.DATE, BillExportField.AMOUNT, BillExportField.NOTE),
            restored.fields,
        )
    }

    @Test
    fun unknownFieldNamesAreDroppedInsteadOfFailingTheRestore() {
        val restored = BillExportRequestCodec.decode(
            "v2;CSV;0;0;0;0;0;0;0;0;0;2;6:FUTURE4:NOTE",
        )!!

        assertEquals(
            setOf(BillExportField.DATE, BillExportField.AMOUNT, BillExportField.NOTE),
            restored.fields,
        )
    }

    @Test
    fun malformedStateIsRejectedInsteadOfCrashing() {
        assertNull(BillExportRequestCodec.decode(""))
        assertNull(BillExportRequestCodec.decode("v2;CSV;0;0;0;0;0;0;0;0;0"))
        assertNull(BillExportRequestCodec.decode("v2;PDF;0;0;0;0;0;0;0;0;0;0"))
        assertNull(BillExportRequestCodec.decode("v1;CSV;0;0;0;0;0;0;0;0;0;0"))
        assertNull(BillExportRequestCodec.decode("v2;CSV;0;0;0;0;1;99:x;0;0;0;0"))
        assertNull(
            BillExportRequestCodec.decode(
                BillExportRequestCodec.encode(
                    BillExportRequest(
                        filter = BillExportFilter(),
                        format = BillExportFormat.CSV,
                        fields = BillExportField.DEFAULT_SELECTION,
                    ),
                ) + ";trailing",
            ),
        )
    }
}
