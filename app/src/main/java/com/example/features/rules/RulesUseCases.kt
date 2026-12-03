package com.example.features.rules

import com.example.data.local.entity.CategorizationRuleEntity
import com.example.features.rules.data.RulesRepository
import kotlinx.coroutines.flow.Flow

class GetRulesUseCase(private val repository: RulesRepository) {
    operator fun invoke(): Flow<List<CategorizationRuleEntity>> = repository.allRules
}
