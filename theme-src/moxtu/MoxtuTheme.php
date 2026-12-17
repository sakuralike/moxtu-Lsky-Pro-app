<?php

namespace Themes\Moxtu;

use App\Contracts\ThemeAbstract;
use App\Http\Middleware\DemoMode;
use App\Http\Middleware\EnsureBindingComplete;
use App\Http\Middleware\Initialize;
use App\Support\Attribute;
use Filament\Forms\Components\CheckboxList;
use Filament\Forms\Components\CodeEditor;
use Filament\Forms\Components\FileUpload;
use Filament\Forms\Components\MarkdownEditor;
use Filament\Forms\Components\Textarea;
use Filament\Forms\Components\TextInput;
use Filament\Schemas\Components\Tabs;
use Illuminate\Support\Facades\Route;
use Illuminate\Support\Facades\Storage;
use Illuminate\View\View;
use Themes\Moxtu\Controllers\AdminTaskController;
use Themes\Moxtu\Controllers\TaskController;

require_once __DIR__.'/MoxtuController.php';

class MoxtuTheme extends ThemeAbstract
{
    public string $id = 'moxtu';
    public string $name = '任务奖励主题';
    public ?string $description = '保留默认界面并增加任务奖励功能。';
    public string $author = 'moxtu';
    public string $version = '1.0.0';
    public ?string $url = null;

    public function routes(): void
    {
        Route::prefix('api/moxtu')->where(['id' => '[0-9]+'])
            ->middleware(['api', 'auth:sanctum', Initialize::class, DemoMode::class, EnsureBindingComplete::class])
            ->group(function () {
                Route::get('access', [TaskController::class, 'access']);
                Route::get('tasks', [TaskController::class, 'index']);
                Route::get('tasks/history', [TaskController::class, 'history']);
                Route::get('tasks/{id}', [TaskController::class, 'show']);
                Route::post('tasks/{id}/ad-session', [TaskController::class, 'start']);
                Route::post('tasks/{id}/share-session', [TaskController::class, 'startShare']);
                Route::post('tasks/{id}/share-complete', [TaskController::class, 'completeShare']);
                Route::post('tasks/{id}/check-in', [TaskController::class, 'checkIn']);
                Route::post('tasks/{id}/click', [TaskController::class, 'click']);
                Route::post('tasks/{id}/complete', [TaskController::class, 'complete']);
                Route::prefix('admin')->group(function () {
                    Route::get('groups', [AdminTaskController::class, 'groups']);
                    Route::get('tasks', [AdminTaskController::class, 'index']);
                    Route::post('tasks', [AdminTaskController::class, 'store']);
                    Route::get('tasks/{id}', [AdminTaskController::class, 'show']);
                    Route::put('tasks/{id}', [AdminTaskController::class, 'update']);
                    Route::delete('tasks/{id}', [AdminTaskController::class, 'destroy']);
                    Route::post('tasks/{id}/enable', [AdminTaskController::class, 'enable']);
                    Route::post('tasks/{id}/disable', [AdminTaskController::class, 'disable']);
                    Route::get('claims', [AdminTaskController::class, 'claims']);
                    Route::get('rewards', [AdminTaskController::class, 'rewards']);
                    Route::post('rewards/{id}/revoke', [AdminTaskController::class, 'revoke']);
                });
            });
        Route::any('/{any}', fn (): View => view("{$this->id}::index"))
            ->where('any', '^(?!api).*');
    }

    public function configurable(): array
    {
        return [
            Tabs::make()->schema([
                Tabs\Tab::make('基础设置')->schema([
                    TextInput::make('payload.title')->label('网站标题')->required()->maxLength(60),
                    TextInput::make('payload.subtitle')->label('网站副标题')->maxLength(60),
                    TextInput::make('payload.icon_url')->label('网站图标地址')->maxLength(512),
                    TextInput::make('payload.keywords')->label('网站关键字')->maxLength(255),
                    Textarea::make('payload.description')->label('网站描述')->maxLength(500),
                    TextInput::make('payload.homepage_title')->label('首页横幅标题')->maxLength(60),
                    Textarea::make('payload.homepage_description')->label('首页横幅描述')->maxLength(400),
                    MarkdownEditor::make('payload.notice')->label('弹出公告'),
                    CheckboxList::make('payload.user_login_types')->label('登录方式')->options([
                        'email' => '邮箱', 'phone' => '手机号', 'username' => '用户名',
                    ]),
                ]),
                Tabs\Tab::make('背景设置')->schema([
                    TextInput::make('payload.homepage_background_image_url')->label('首页背景图地址')->url(),
                    TextInput::make('payload.auth_page_background_image_url')->label('授权页背景图地址')->url(),
                    FileUpload::make('payload.homepage_background_images')->label('首页背景图')
                        ->multiple()->image()->imageEditor()->disk('public')->directory('theme-moxtu'),
                    FileUpload::make('payload.auth_page_background_images')->label('授权页背景图')
                        ->multiple()->image()->imageEditor()->disk('public')->directory('theme-moxtu'),
                ]),
                Tabs\Tab::make('高级设置')->schema([
                    CodeEditor::make('payload.custom_css')->label('自定义 CSS')->language(CodeEditor\Enums\Language::Css),
                ]),
            ]),
        ];
    }

    public function casts(): array
    {
        $images = fn ($value) => is_array($value)
            ? array_map(fn ($path) => $path ? Storage::disk('public')->url($path) : null, $value)
            : [];

        return [
            'homepage_background_images' => new Attribute(get: $images),
            'auth_page_background_images' => new Attribute(get: $images),
        ];
    }
}
