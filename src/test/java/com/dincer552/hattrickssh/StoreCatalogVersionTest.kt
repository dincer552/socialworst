package com.dincer552.hattrickssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StoreCatalogVersionTest {
    // Regression coverage: the store must not derive Android versionCode from a semantic-version patch; release metadata remains explicit.
    @Test fun resolvesVersionCodeFromExactCatalogTagMapping() {
        assertEquals(5, StoreCatalogManager.resolveReleaseVersionCode("v2.0.0", "2.0.0", 5))
    }

    @Test fun handlesTagsWithOrWithoutVPrefix() {
        assertEquals(199, StoreCatalogManager.resolveReleaseVersionCode("1.0.199", "v1.0.199", 199))
    }

    @Test fun rejectsStaleCatalogInsteadOfUsingSemanticPatchAsVersionCode() {
        // v2.0.0 must never be interpreted as Android versionCode 0.
        assertNull(StoreCatalogManager.resolveReleaseVersionCode("v2.0.0", "1.0.2", 2))
    }

    @Test fun usesExplicitReleaseVersionCodeWhenCatalogIsStale() {
        assertEquals(5, StoreCatalogManager.resolveReleaseVersionCode(
            "v2.0.0", "1.0.2", 2, "Release notes\nVersion-Code: 5\nTest build"
        ))
    }

    @Test fun rejectsMissingOrInvalidCatalogVersionCode() {
        assertNull(StoreCatalogManager.resolveReleaseVersionCode("v2.0.0", "2.0.0", 0))
        assertNull(StoreCatalogManager.resolveReleaseVersionCode("v2.0.0", "2.0.0", -1))
    }
}
