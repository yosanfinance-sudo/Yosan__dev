package com.example.features.reports

import com.example.data.local.entity.CompanyExpenseEntity
import com.example.features.reports.data.ReportsRepository
import kotlinx.coroutines.flow.Flow

class GetCompanyExpensesUseCase(private val repository: ReportsRepository) {
    operator fun invoke(): Flow<List<CompanyExpenseEntity>> = repository.allCompanyExpenses
}
