package com.example

import com.example.features.notifications.NotificationDestination
import com.example.features.notifications.NotificationRouter
import com.example.features.notifications.NotificationTarget
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationRoutingTest {

    private fun dest(target: String) = NotificationRouter.routeFor(target).destination

    @Test
    fun eachNotificationOpensItsOwnSection() {
        assertEquals(NotificationDestination.UPDATE, dest(NotificationTarget.UPDATE))
        assertEquals(NotificationDestination.BUDGET, dest(NotificationTarget.BUDGET))
        assertEquals(NotificationDestination.LENDING, dest(NotificationTarget.LENDING))
        assertEquals(NotificationDestination.REPORTS, dest(NotificationTarget.REPORTS))
        assertEquals(NotificationDestination.DASHBOARD, dest(NotificationTarget.DASHBOARD))
        assertEquals(NotificationDestination.BACKUP_SETTINGS, dest(NotificationTarget.BACKUP))
        assertEquals(NotificationDestination.PENDING_REVIEW, dest(NotificationTarget.PENDING_REVIEW))
        assertEquals(NotificationDestination.TRANSACTIONS, dest(NotificationTarget.TRANSACTIONS))
        assertEquals(NotificationDestination.TRANSACTIONS, dest("something-old"))
    }

    @Test
    fun bigSpendOpensThatTransaction() {
        val route = NotificationRouter.routeFor(NotificationTarget.forTransaction(42L))
        assertEquals(NotificationDestination.TRANSACTION, route.destination)
        assertEquals(42L, route.transactionId)
        assertEquals(NotificationDestination.TRANSACTIONS, dest("transaction:abc"))
    }
}
