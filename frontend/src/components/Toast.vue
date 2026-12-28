<template>
  <div class="toast-container">
    <transition-group name="toast">
      <div v-for="t in toasts" :key="t.id" class="toast" :class="`toast-${t.type}`">
        {{ t.message }}
      </div>
    </transition-group>
  </div>
</template>

<script setup>
import { toasts } from '../composables/useToast'
</script>
