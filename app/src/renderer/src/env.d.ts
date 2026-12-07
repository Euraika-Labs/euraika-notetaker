/// <reference types="vite/client" />
import type { EuraikaNotetakerApi } from '../../shared/types'

declare global {
  interface Window { notetaker: EuraikaNotetakerApi }
}
