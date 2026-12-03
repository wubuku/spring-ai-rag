import { HttpOperatorClient } from './httpOperatorClient';
import { mockOperatorRepository } from './mockRepository';
import type { OperatorClient } from './operatorContract';

const rawMode = (import.meta.env.VITE_OPERATOR_CLIENT ?? 'real').toLowerCase();

export const operatorClient: OperatorClient =
  rawMode === 'mock' ? mockOperatorRepository : new HttpOperatorClient();
