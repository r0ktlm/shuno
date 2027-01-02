//! Model loading and caching with memory-aware single-model swapping.

use std::path::Path;
use std::sync::Arc;

use crate::{ModelPaths, ShunoError, cpu};

pub struct ModelCache {
    paths: ModelPaths,
    keep_two_models: bool,
    threads: usize,
    bn: Option<Arc<tinyasr::Models>>,
    en: Option<Arc<tinyasr::Models>>,
    extra: Option<(String, Arc<tinyasr::Models>)>,
    lid: Option<Arc<tinyasr::lid::Model>>,
}

impl ModelCache {
    pub fn new(paths: ModelPaths, keep_two_models: bool) -> Self {
        let threads = cpu::pin_to_big_cores();
        Self {
            paths,
            keep_two_models,
            threads,
            bn: None,
            en: None,
            extra: None,
            lid: None,
        }
    }

    pub fn paths(&self) -> &ModelPaths {
        &self.paths
    }

    /// Override the TinyASR worker thread count (additive helper for desktop).
    pub fn set_threads(&mut self, threads: usize) {
        self.threads = threads.clamp(1, 8);
    }

    /// Update model paths at runtime (e.g., after an on-demand language download).
    pub fn update_paths(&mut self, paths: ModelPaths) {
        if self.paths.bn != paths.bn {
            self.bn = None;
        }
        if self.paths.en != paths.en {
            self.en = None;
        }
        if self.paths.lid != paths.lid || self.paths.vad != paths.vad {
            self.lid = None;
            self.bn = None;
            self.en = None;
            self.extra = None;
        }
        self.paths = paths;
    }

    pub fn low_cpu(&self) -> bool {
        !self.keep_two_models
    }

    pub fn get_bn(&mut self) -> Result<Arc<tinyasr::Models>, ShunoError> {
        if let Some(m) = &self.bn {
            return Ok(Arc::clone(m));
        }
        let path = self.paths.bn.clone().ok_or(ShunoError::ModelMissing)?;
        if !self.keep_two_models {
            self.en = None;
            self.extra = None;
        }
        let loaded = self.load_asr_file(&path)?;
        self.bn = Some(Arc::clone(&loaded));
        Ok(loaded)
    }

    pub fn get_en(&mut self) -> Result<Arc<tinyasr::Models>, ShunoError> {
        if let Some(m) = &self.en {
            return Ok(Arc::clone(m));
        }
        let path = self.paths.en.clone().ok_or(ShunoError::ModelMissing)?;
        if !self.keep_two_models {
            self.bn = None;
            self.extra = None;
        }
        let loaded = self.load_asr_file(&path)?;
        self.en = Some(Arc::clone(&loaded));
        Ok(loaded)
    }

    pub fn get_fixed(
        &mut self,
        code: &str,
        model_path: &str,
    ) -> Result<Arc<tinyasr::Models>, ShunoError> {
        if code.eq_ignore_ascii_case("bn")
            && self
                .paths
                .bn
                .as_deref()
                .is_some_and(|p| p == model_path || model_path.is_empty())
        {
            return self.get_bn();
        }
        if code.eq_ignore_ascii_case("en")
            && self
                .paths
                .en
                .as_deref()
                .is_some_and(|p| p == model_path || model_path.is_empty())
        {
            return self.get_en();
        }

        if let Some((cached_path, m)) = &self.extra
            && cached_path == model_path
        {
            return Ok(Arc::clone(m));
        }

        if !self.keep_two_models {
            self.bn = None;
            self.en = None;
        }
        self.extra = None;
        let loaded = self.load_asr_file(model_path)?;
        self.extra = Some((model_path.to_string(), Arc::clone(&loaded)));
        Ok(loaded)
    }

    pub fn get_lid(&mut self) -> Result<Arc<tinyasr::lid::Model>, ShunoError> {
        if let Some(m) = &self.lid {
            return Ok(Arc::clone(m));
        }
        if !Path::new(&self.paths.lid).is_file() || !Path::new(&self.paths.vad).is_file() {
            return Err(ShunoError::ModelMissing);
        }
        let mut lid = tinyasr::lid::Model::from_file(&self.paths.lid).map_err(|e| {
            ShunoError::ModelBroken {
                reason: format!("lid load failed: {e}"),
            }
        })?;
        let vad_bytes = std::fs::read(&self.paths.vad).map_err(|_| ShunoError::ModelMissing)?;
        lid.set_vad(&vad_bytes).map_err(|e| ShunoError::ModelBroken {
            reason: format!("vad load for lid failed: {e}"),
        })?;
        lid.set_threads(self.threads);
        let arc = Arc::new(lid);
        self.lid = Some(Arc::clone(&arc));
        Ok(arc)
    }

    pub fn unload_models(&mut self) {
        self.bn = None;
        self.en = None;
        self.extra = None;
        self.lid = None;
    }

    fn load_asr_file(&self, asr_path: &str) -> Result<Arc<tinyasr::Models>, ShunoError> {
        if asr_path.is_empty()
            || !Path::new(asr_path).is_file()
            || !Path::new(&self.paths.vad).is_file()
        {
            return Err(ShunoError::ModelMissing);
        }
        let mut models = tinyasr::Models::load_file(asr_path, &self.paths.vad).map_err(|e| {
            ShunoError::ModelBroken {
                reason: format!("asr load failed ({asr_path}): {e}"),
            }
        })?;
        models.set_threads(self.threads);
        Ok(Arc::new(models))
    }
}
