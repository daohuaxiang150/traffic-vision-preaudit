import type { ScoringWeightsUpdateRequest } from '@/types/api'

export interface WeightValidationResult {
  valid: boolean
  weightSum: number
  weightSumValid: boolean
  thresholdValid: boolean
  errors: string[]
}

export function roundWeight4(value: number): number {
  if (!Number.isFinite(value)) {
    return 0
  }
  return Math.round((value + Math.sign(value) * 1e-12) * 10000) / 10000
}

export function validateScoringWeights(input: ScoringWeightsUpdateRequest): WeightValidationResult {
  const rawWeights = [input.wCompleteness, input.wDefect, input.wVision, input.wHotspot]
  const errors: string[] = []

  const allInRange = rawWeights.every((w) => Number.isFinite(w) && w >= 0 && w <= 1)
  if (!allInRange) {
    errors.push('四维权重均须处于 [0, 1] 区间内')
  }

  const roundedWeights = rawWeights.map((w) => roundWeight4(w))
  const weightSum = Number(roundedWeights.reduce((acc, item) => acc + item, 0).toFixed(4))
  const weightSumValid = allInRange && Math.abs(weightSum - 1) <= 0.0001
  if (!weightSumValid) {
    errors.push(`四维权重之和必须等于 1.0000（当前为 ${weightSum.toFixed(4)}，允许误差 ±0.0001）`)
  }

  const thresholdValid =
    Number.isFinite(input.tierMinorMin) &&
    Number.isFinite(input.tierHighMin) &&
    input.tierMinorMin > 0 &&
    input.tierMinorMin < input.tierHighMin &&
    input.tierHighMin <= 100

  if (!thresholdValid) {
    errors.push('分级阈值须满足 0 < 瑕疵核验下限(tierMinorMin) < 高优队列下限(tierHighMin) <= 100')
  }

  return {
    valid: allInRange && weightSumValid && thresholdValid,
    weightSum,
    weightSumValid,
    thresholdValid,
    errors
  }
}
