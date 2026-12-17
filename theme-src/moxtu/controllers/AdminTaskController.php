<?php

namespace Themes\Moxtu\Controllers;

use Illuminate\Http\Request;
use Illuminate\Support\Carbon;
use Illuminate\Support\Facades\DB;
use Illuminate\Support\Facades\Storage;
use Illuminate\Support\Facades\Validator;
use Illuminate\Support\Str;
use Illuminate\Validation\Rule;
use Illuminate\Validation\ValidationException;

class AdminTaskController extends MoxtuController
{
    protected function administrator(Request $request)
    {
        $user = $this->authenticatedUser($request);
        abort_unless($user && $user->is_admin, 403, '需要管理员权限');
        return $user;
    }

    protected function values(Request $request, ?object $existing = null): array
    {
        $plain = static fn ($attribute, $value, $fail) => $value !== strip_tags((string) $value)
            ? $fail('请输入纯文本，不允许 HTML 标签') : null;
        $requestedType = $request->input('type');
        $data = Validator::make($request->all(), [
            'slug' => ['nullable', 'string', 'max:120', 'regex:/^[a-z0-9]+(?:-[a-z0-9]+)*$/', Rule::unique('moxtu_tasks')->ignore($existing?->id)],
            'title' => ['required', 'string', 'max:160', $plain],
            'description' => ['nullable', 'string', 'max:10000', $plain],
            'type' => ['required', Rule::in(['ad', 'share', 'checkin'])],
            'ad_title' => ['required_if:type,ad', 'nullable', 'string', 'max:160', $plain],
            'ad_text' => ['nullable', 'string', 'max:10000', $plain],
            'ad_url' => ['nullable', 'url:http,https', 'max:2048'],
            'ad_image' => [
                $requestedType === 'ad' && (!$existing || $existing->type !== 'ad' || !$existing->ad_image_path) ? 'required' : 'nullable',
                'file', 'image', 'mimes:jpg,jpeg,png,gif,webp', 'max:10240',
            ],
            'countdown_seconds' => [
                'required_if:type,ad',
                'nullable',
                'integer',
                $requestedType === 'ad' ? 'between:1,3600' : 'between:0,3600',
            ],
            'period' => ['required_if:type,ad,share', 'nullable', Rule::in(['once', 'daily', 'weekly', 'monthly'])],
            'max_claims' => ['required', 'integer', 'between:0,1000000'],
            'reward_type' => ['required', Rule::in(['capacity', 'group', 'combined'])],
            'reward_config' => ['required', 'array'],
            'validator_config' => ['nullable', 'array'],
            'validator_config.required_photo_count' => ['exclude_unless:type,share', 'required_if:type,share', 'integer', 'between:1,20'],
            'validator_config.streak_days' => ['exclude_unless:type,checkin', 'required_if:type,checkin', 'integer', 'between:2,365'],
            'reward_config.capacity_kib' => ['nullable', 'integer', 'between:1,1099511627776'],
            'reward_config.group_id' => ['nullable', 'integer', 'min:1'],
            'reward_config.duration_seconds' => ['required', 'integer', 'between:0,315360000'],
            'reward_config.delay_seconds' => ['nullable', 'integer', 'between:0,315360000'],
            'active_from' => ['nullable', 'date_format:Y-m-d H:i:s'],
            'active_until' => ['nullable', 'date_format:Y-m-d H:i:s', 'after:active_from'],
            'enabled' => ['required', 'boolean'],
            'sort' => ['required', 'integer', 'between:-1000000,1000000'],
        ])->validate();
        if ($existing && $existing->type !== $data['type']
            && (DB::table('moxtu_task_claims')->where('task_id', $existing->id)->exists()
                || DB::table('moxtu_task_checkins')->where('task_id', $existing->id)->exists())) {
            throw ValidationException::withMessages(['type' => '任务已有领取或签到记录，不能更改类型']);
        }
        $config = $data['reward_config'];
        if (in_array($data['reward_type'], ['capacity', 'combined'], true) && empty($config['capacity_kib'])) {
            throw ValidationException::withMessages(['reward_config.capacity_kib' => '请设置容量奖励']);
        }
        if (in_array($data['reward_type'], ['group', 'combined'], true)) {
            if (!$this->rewardGroups()->where('candidate.id', (int) ($config['group_id'] ?? 0))->exists()) {
                throw ValidationException::withMessages(['reward_config.group_id' => '请选择有效的任务专用奖励组']);
            }
            if ((int) $config['duration_seconds'] <= 0 || (int) ($config['delay_seconds'] ?? 0) !== 0) {
                throw ValidationException::withMessages(['reward_config.duration_seconds' => '角色组奖励必须设置有效期并立即生效']);
            }
        }
        $duration = (int) $config['duration_seconds'];
        $delay = (int) ($config['delay_seconds'] ?? 0);
        $validatorConfig = match ($data['type']) {
            'share' => ['required_photo_count' => (int) $data['validator_config']['required_photo_count']],
            'checkin' => ['streak_days' => (int) $data['validator_config']['streak_days']],
            default => [],
        };
        $attributes = [
            'slug' => $data['slug'] ?? $existing?->slug ?? 'task-'.Str::lower(Str::random(16)),
            'title' => $data['title'],
            'description' => $data['description'] ?? '',
            'type' => $data['type'],
            'validator_config' => json_encode($validatorConfig),
            'ad_title' => $data['type'] === 'ad' ? $data['ad_title'] : null,
            'ad_text' => $data['type'] === 'ad' ? ($data['ad_text'] ?? '') : null,
            'ad_url' => $data['type'] === 'ad' ? ($data['ad_url'] ?? null) : null,
            'countdown_seconds' => $data['type'] === 'ad' ? (int) $data['countdown_seconds'] : 1,
            'period' => $data['type'] === 'checkin' ? 'daily' : $data['period'],
            'max_claims' => (int) $data['max_claims'],
            'reward_type' => $data['reward_type'],
            'reward_config' => json_encode(array_filter([
                'capacity_kib' => isset($config['capacity_kib']) ? (int) $config['capacity_kib'] : null,
                'group_id' => isset($config['group_id']) ? (int) $config['group_id'] : null,
                'duration_seconds' => $duration,
                'delay_seconds' => $delay,
            ], static fn ($value) => $value !== null)),
            'active_from' => ($data['active_from'] ?? null) ?: null,
            'active_until' => ($data['active_until'] ?? null) ?: null,
            'enabled' => (bool) $data['enabled'],
            'sort' => (int) $data['sort'],
            'updated_at' => now(),
        ];
        if ($data['type'] !== 'ad') {
            $attributes['ad_image_path'] = null;
        } elseif ($request->hasFile('ad_image')) {
            $attributes['ad_image_path'] = $request->file('ad_image')->store('task-ads', 'public');
            abort_unless($attributes['ad_image_path'], 500, '广告图片保存失败');
        }

        return $attributes;
    }

    public function groups(Request $request)
    {
        $this->administrator($request);
        return $this->success($this->rewardGroups()->orderBy('candidate.id')->get()->map(function ($group) {
            $options = $this->jsonConfig($group->options);
            return [
                'id' => $group->id, 'name' => $group->name,
                'limit_concurrent_upload' => $options['limit_concurrent_upload'] ?? 0,
                'limit_per_minute' => $options['limit_per_minute'] ?? 0,
            ];
        }));
    }

    public function index(Request $request)
    {
        $this->administrator($request);
        return $this->success(DB::table('moxtu_tasks')->whereNull('deleted_at')->orderBy('sort')->orderBy('id')
            ->get()->map(fn ($task) => $this->taskPayload($task)));
    }

    public function show(Request $request, int $id)
    {
        $this->administrator($request);
        $task = DB::table('moxtu_tasks')->whereNull('deleted_at')->where('id', $id)->first();
        abort_unless($task, 404, '任务不存在');
        return $this->success($this->taskPayload($task));
    }

    public function store(Request $request)
    {
        $user = $this->administrator($request);
        $values = $this->values($request);
        try {
            $id = DB::table('moxtu_tasks')->insertGetId([...$values, 'created_by' => $user->id, 'created_at' => now()]);
        } catch (\Throwable $error) {
            if (isset($values['ad_image_path'])) {
                Storage::disk('public')->delete($values['ad_image_path']);
            }
            throw $error;
        }

        return $this->success($this->taskPayload(DB::table('moxtu_tasks')->where('id', $id)->first()), 201);
    }

    public function update(Request $request, int $id)
    {
        $this->administrator($request);
        $oldImagePath = null;
        $response = DB::transaction(function () use ($request, $id, &$oldImagePath) {
            $task = DB::table('moxtu_tasks')->where('id', $id)->whereNull('deleted_at')->lockForUpdate()->first();
            abort_unless($task, 404, '任务不存在');
            $oldImagePath = $task->ad_image_path;
            $values = $this->values($request, $task);
            try {
                DB::table('moxtu_tasks')->where('id', $id)->update($values);
                DB::table('moxtu_task_claims')->where('task_id', $id)->where('status', 'pending')
                    ->update(['status' => 'rejected', 'updated_at' => now()]);
            } catch (\Throwable $error) {
                if (isset($values['ad_image_path'])) Storage::disk('public')->delete($values['ad_image_path']);
                throw $error;
            }
            return $this->success($this->taskPayload(DB::table('moxtu_tasks')->where('id', $id)->first()));
        });
        $newImagePath = DB::table('moxtu_tasks')->where('id', $id)->value('ad_image_path');
        if ($oldImagePath && $oldImagePath !== $newImagePath) {
            Storage::disk('public')->delete($oldImagePath);
        }

        return $response;
    }

    public function destroy(Request $request, int $id)
    {
        return $this->state($request, $id, false, true);
    }

    public function enable(Request $request, int $id)
    {
        return $this->state($request, $id, true);
    }

    public function disable(Request $request, int $id)
    {
        return $this->state($request, $id, false);
    }

    protected function state(Request $request, int $id, bool $enabled, bool $delete = false)
    {
        $this->administrator($request);
        return DB::transaction(function () use ($id, $enabled, $delete) {
            $task = DB::table('moxtu_tasks')->where('id', $id)->whereNull('deleted_at')->lockForUpdate()->first();
            abort_unless($task, 404, '任务不存在');
            DB::table('moxtu_tasks')->where('id', $id)->update([
                'enabled' => $enabled, 'updated_at' => now(), 'deleted_at' => $delete ? now() : null,
            ]);
            DB::table('moxtu_task_claims')->where('task_id', $id)->where('status', 'pending')
                ->update(['status' => 'rejected', 'updated_at' => now()]);
            return $this->success(['enabled' => $enabled, 'deleted' => $delete]);
        });
    }

    public function claims(Request $request)
    {
        $this->administrator($request);
        $rows = DB::table('moxtu_task_claims as c')->join('moxtu_tasks as t', 't.id', '=', 'c.task_id')
            ->join('users as u', 'u.id', '=', 'c.user_id')->orderByDesc('c.id')->limit(200)
            ->get(['c.id', 'c.task_id', 'c.user_id', 'c.period_key', 'c.status', 'c.started_at', 'c.eligible_at',
                'c.expires_at', 'c.clicked_at', 'c.completed_at', 't.title as task_title', 'u.username']);
        return $this->success($rows);
    }

    public function rewards(Request $request)
    {
        $this->administrator($request);
        $rows = DB::table('moxtu_reward_ledger as r')->join('moxtu_task_claims as c', 'c.id', '=', 'r.claim_id')
            ->join('moxtu_tasks as t', 't.id', '=', 'c.task_id')->join('users as u', 'u.id', '=', 'r.user_id')
            ->orderByDesc('r.id')->limit(200)->get(['r.*', 't.title as task_title', 'u.username'])
            ->map(function ($row) {
                $row->metadata = $this->jsonConfig($row->metadata);
                if ($row->status === 'granted' && $row->expires_at && Carbon::parse($row->expires_at)->lte(now())) {
                    $row->status = 'expired';
                }
                $row->can_revoke = $row->status === 'granted' && Carbon::parse($row->starts_at)->gt(now());
                return $row;
            });
        return $this->success($rows);
    }

    public function revoke(Request $request, int $id)
    {
        $this->administrator($request);
        return DB::transaction(function () use ($id) {
            $ledger = DB::table('moxtu_reward_ledger')->where('id', $id)->lockForUpdate()->first();
            abort_unless($ledger && $ledger->status === 'granted' && Carbon::parse($ledger->starts_at)->gt(now()), 409, '只能作废尚未生效的奖励');
            $table = $ledger->reward_type === 'capacity' ? 'user_capacities' : 'user_groups';
            $changed = DB::table($table)->where('id', $ledger->native_record_id)->where('user_id', $ledger->user_id)
                ->where('from', 'system')->whereNull('order_id')->whereNull('deleted_at')
                ->where('started_at', $ledger->starts_at)->where('started_at', '>', now())
                ->update(['deleted_at' => now(), 'updated_at' => now()]);
            abort_unless($changed === 1, 409, '原生权益已变更，无法作废');
            DB::table('moxtu_reward_ledger')->where('id', $id)->update(['status' => 'revoked', 'updated_at' => now()]);
            return $this->success(['revoked' => true]);
        });
    }
}
