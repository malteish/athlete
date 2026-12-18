package malteish.athlete.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class AppThemeTest {
    @Test
    fun newInstallsAndUnknownValuesKeepTheOriginalTheme() {
        assertEquals(AppTheme.DARK, AppTheme.fromKey(null))
        assertEquals(AppTheme.DARK, AppTheme.fromKey("unknown"))
    }

    @Test
    fun eachStoredKeyRestoresItsTheme() {
        for (theme in AppTheme.entries) assertEquals(theme, AppTheme.fromKey(theme.key))
    }
}
