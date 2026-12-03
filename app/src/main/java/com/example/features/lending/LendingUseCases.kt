package com.example.features.lending

import com.example.data.local.entity.LoanEntity
import com.example.features.lending.data.LendingRepository
import kotlinx.coroutines.flow.Flow

class GetLoansUseCase(private val repository: LendingRepository) {
    operator fun invoke(): Flow<List<LoanEntity>> = repository.allLoans
}
